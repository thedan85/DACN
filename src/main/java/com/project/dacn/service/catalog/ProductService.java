package com.project.dacn.service.catalog;

import com.project.dacn.common.constant.ProductStatus;
import com.project.dacn.common.exception.DuplicateResourceException;
import com.project.dacn.common.exception.ResourceNotFoundException;
import com.project.dacn.common.response.PageResponse;
import com.project.dacn.common.util.BusinessId;
import com.project.dacn.dto.request.catalog.ProductCreateRequest;
import com.project.dacn.dto.request.catalog.ProductFilter;
import com.project.dacn.dto.request.catalog.ProductUpdateRequest;
import com.project.dacn.dto.response.catalog.MediaResponse;
import com.project.dacn.dto.response.catalog.ProductAttributeValueResponse;
import com.project.dacn.dto.response.catalog.ProductDetailResponse;
import com.project.dacn.dto.response.catalog.ProductResponse;
import com.project.dacn.dto.response.catalog.VariantAttributeValueResponse;
import com.project.dacn.dto.response.catalog.VariantDetailResponse;
import com.project.dacn.dto.response.engagement.ReviewResponse;
import com.project.dacn.service.engagement.ReviewService;
import com.project.dacn.entity.catalog.Category;
import com.project.dacn.entity.catalog.Media;
import com.project.dacn.entity.catalog.Product;
import com.project.dacn.entity.catalog.Variant;
import com.project.dacn.mapper.catalog.CatalogMapper;
import com.project.dacn.repository.catalog.CategoryRepository;
import com.project.dacn.repository.catalog.MediaRepository;
import com.project.dacn.repository.catalog.ProductDetailBaseRow;
import com.project.dacn.repository.catalog.ProductPriceRange;
import com.project.dacn.repository.catalog.ProductRepository;
import com.project.dacn.repository.catalog.VariantAttributeValueRepository;
import com.project.dacn.repository.catalog.VariantRepository;
import com.project.dacn.spec.ProductSpecs;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@Transactional
@RequiredArgsConstructor
public class ProductService {

    private static final Pattern SLUG_PATTERN =
            Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");

    private static final int MAX_SLUG_LENGTH = 255;

    /**
     * The remote database costs ~220ms per round trip. Cached product payloads
     * deliberately carry no stock (it changes on checkout), but re-reading it
     * from the DB on every hit dominated response time. A short-lived,
     * process-local snapshot collapses concurrent reads into one query per key
     * while bounding staleness to two seconds. Checkout re-checks stock inside
     * a conditional UPDATE, so a stale display value cannot oversell.
     */
    private static final Duration STOCK_SNAPSHOT_TTL = Duration.ofSeconds(2);
    private final ConcurrentHashMap<String, StockSnapshot> stockSnapshots =
            new ConcurrentHashMap<>();

    private record StockSnapshot(int stock, Long stockRevision, long expiresAtNanos) {
    }

    /**
     * Literal paths under /api/v1/products that would shadow a product detail
     * route if used as a slug. A product named "Search" becomes "search-2".
     */
    private static final Set<String> RESERVED_SLUGS = Set.of("search");

    private static final TypeReference<ProductResponse> PRODUCT_RESPONSE = new TypeReference<>() {
    };
    private static final TypeReference<PageResponse<ProductResponse>> PRODUCT_PAGE = new TypeReference<>() {
    };
    private static final TypeReference<ProductDetailResponse> PRODUCT_DETAIL = new TypeReference<>() {
    };

    private final ProductRepository repo;
    private final CategoryRepository categoryRepo;
    private final VariantRepository variantRepo;
    private final MediaRepository mediaRepo;
    private final VariantAttributeValueRepository variantAttributeValueRepo;
    private final ReviewService reviewService;
    private final CatalogMapper mapper;
    private final CatalogCache cache;

    public PageResponse<ProductResponse> search(ProductFilter filter, Pageable pageable) {
        // Strip before both the query and the cache key, so " a" and "a" agree.
        // Blank categoryId means "no filter"; the key builder collapses it too.
        String categoryId = filter.categoryId() == null ? null : filter.categoryId().strip();
        ProductFilter effective = new ProductFilter(
                filter.keyword() == null ? null : filter.keyword().strip(),
                filter.status(),
                categoryId == null || categoryId.isEmpty() ? null : categoryId,
                filter.minPrice(), filter.maxPrice(), filter.sort());
        validatePriceRange(effective);
        // Sorting is driven by ProductSort inside ProductSpecs. Drop any Sort
        // parsed from the generic `sort` query param by the Pageable resolver,
        // otherwise Spring Data appends an invalid property order.
        Pageable cleanPageable = withoutSort(pageable);
        if (!CatalogCacheKeys.isCacheableSearch(effective, cleanPageable)) {
            return searchFromDb(effective, cleanPageable);
        }
        OptionalLong generation = cache.currentGeneration(CatalogCacheKeys.PRODUCT_SCOPE);
        if (generation.isEmpty()) {
            return searchFromDb(effective, cleanPageable);
        }
        String key = CatalogCacheKeys.productSearch(generation.getAsLong(), effective, cleanPageable);
        Optional<PageResponse<ProductResponse>> cached = cache.get(key, PRODUCT_PAGE);
        if (cached.isPresent()) {
            return overlayProductStock(cached.get());
        }
        PageResponse<ProductResponse> response = searchFromDb(effective, cleanPageable);
        if (!response.getContent().isEmpty()) {
            cache.put(key, scrubProductStock(response), CatalogCacheKeys.PRODUCT_PAGE_TTL);
        }
        return response;
    }

    private PageResponse<ProductResponse> searchFromDb(ProductFilter filter, Pageable cleanPageable) {
        // A category filter covers the whole subtree: a parent category page
        // must list products filed under any descendant category.
        Set<String> categoryIds = filter.categoryId() == null
                ? null
                : categorySubtree(filter.categoryId());
        // DELETED is hidden by @SQLRestriction on Product; route explicit DELETED
        // requests through the native admin query that bypasses that restriction.
        if (filter.status() == ProductStatus.DELETED) {
            // Native LIKE has no null handling: an empty keyword matches every name.
            String keyword = filter.keyword() == null ? "" : filter.keyword();
            Page<Product> page = categoryIds == null
                    ? repo.findByStatusIncludingDeleted(
                            ProductStatus.DELETED.name(), keyword, cleanPageable)
                    : repo.findByStatusIncludingDeletedInCategories(
                            ProductStatus.DELETED.name(), keyword, categoryIds, cleanPageable);
            return toPageResponse(page);
        }
        Page<Product> page = repo.findAll(ProductSpecs.filter(filter, categoryIds), cleanPageable);
        return toPageResponse(page);
    }

    /**
     * The requested category plus every descendant. The seeded category tree is
     * small and shallow, so resolving it in memory beats a DB-specific recursive
     * CTE. Switch to a recursive query if the tree grows large.
     */
    private Set<String> categorySubtree(String rootId) {
        Map<String, List<String>> childrenByParent = new HashMap<>();
        for (Category category : categoryRepo.findByDeletedFalse()) {
            Category parent = category.getParent();
            if (parent != null) {
                childrenByParent.computeIfAbsent(parent.getCategoryId(), key -> new ArrayList<>())
                        .add(category.getCategoryId());
            }
        }
        Set<String> ids = new LinkedHashSet<>();
        Deque<String> pending = new ArrayDeque<>(List.of(rootId));
        while (!pending.isEmpty()) {
            String id = pending.poll();
            if (ids.add(id)) {
                pending.addAll(childrenByParent.getOrDefault(id, List.of()));
            }
        }
        return ids;
    }

    public ProductResponse getBySlug(String slug) {
        return getBySlug(slug, false);
    }

    /**
     * @param includeHidden true only for callers holding the catalog-manage
     *                      permission; DRAFT/INACTIVE are otherwise 404.
     */
    public ProductResponse getBySlug(String slug, boolean includeHidden) {
        if (includeHidden) {
            return toResponse(requireBySlug(slug, true));
        }
        OptionalLong generation = cache.currentGeneration(CatalogCacheKeys.PRODUCT_SCOPE);
        if (generation.isEmpty()) {
            return toResponse(requireBySlug(slug, false));
        }
        String key = CatalogCacheKeys.productSlug(generation.getAsLong(), slug);
        Optional<ProductResponse> cached = cache.get(key, PRODUCT_RESPONSE);
        if (cached.isPresent()) {
            return withStock(cached.get(), productStock(cached.get().productId()));
        }
        ProductResponse response = toResponse(requireBySlug(slug, false));
        cache.put(key, withStock(response, null), CatalogCacheKeys.PRODUCT_SLUG_TTL);
        return response;
    }

    /**
     * Storefront detail payload: the cached flat product plus its relation
     * lists. Public, standard, unsorted review pages are cached for five minutes;
     * stock is refreshed on every hit, and staff reads are never cached.
     * customerId in reviews is only populated for admins/employees.
     */
    public ProductDetailResponse getDetail(String slug, boolean includeHidden, Pageable reviewPage) {
        if (includeHidden
                || !CatalogCacheKeys.isCacheablePage(reviewPage)
                || !reviewPage.getSort().isUnsorted()) {
            return getDetailFromDb(slug, includeHidden, reviewPage);
        }
        OptionalLong generation = cache.currentGeneration(CatalogCacheKeys.PRODUCT_SCOPE);
        if (generation.isEmpty()) {
            return getDetailFromDb(slug, false, reviewPage);
        }
        String key = CatalogCacheKeys.productDetail(generation.getAsLong(), slug, reviewPage);
        Optional<ProductDetailResponse> cached = cache.get(key, PRODUCT_DETAIL);
        if (cached.isPresent()) {
            return overlayDetailStock(cached.get());
        }
        ProductDetailResponse response = getDetailFromDb(slug, false, reviewPage);
        cache.put(key, scrubDetailStock(response), CatalogCacheKeys.PRODUCT_DETAIL_AGGREGATE_TTL);
        return response;
    }

    private ProductDetailResponse getDetailFromDb(String slug, boolean includeHidden,
            Pageable reviewPage) {
        // Phase 1: product + category + thumbnail + product attributes + variants.
        List<ProductDetailBaseRow> rows = repo.findDetailBaseBySlug(slug);
        if (rows.isEmpty()
                || (!includeHidden && rows.get(0).status() != ProductStatus.ACTIVE)) {
            throw new ResourceNotFoundException("product not found: " + slug);
        }
        ProductDetailBaseRow base = rows.get(0);

        // Attribute rows repeat per variant in the flat result; business ids
        // dedupe them, and insertion order keeps the attribute query order.
        Map<String, ProductAttributeValueResponse> attributesById = new LinkedHashMap<>();
        record VariantBase(String variantId, String sku, BigDecimal price, Integer stock, Long stockRevision) {
        }
        Map<String, VariantBase> variantsById = new LinkedHashMap<>();
        for (ProductDetailBaseRow row : rows) {
            if (row.productValueId() != null && row.attributeId() != null) {
                attributesById.putIfAbsent(row.productValueId(),
                        new ProductAttributeValueResponse(
                                row.productValueId(), row.productId(), row.attributeId(),
                                row.attributeName(), row.attributeValueId(),
                                row.attributeValue(), row.attributeCreatedAt()));
            }
            if (row.variantId() != null) {
                variantsById.putIfAbsent(row.variantId(), new VariantBase(
                        row.variantId(), row.sku(), row.price(), row.stock(), row.stockRevision()));
            }
        }

        // Same aggregate as VariantRepository.findPriceRangesByProductIds:
        // MIN/MAX ignore nulls, and no variants means null/null/0.
        BigDecimal minPrice = null;
        BigDecimal maxPrice = null;
        int stock = 0;
        for (VariantBase variant : variantsById.values()) {
            if (variant.price() != null) {
                if (minPrice == null || variant.price().compareTo(minPrice) < 0) {
                    minPrice = variant.price();
                }
                if (maxPrice == null || variant.price().compareTo(maxPrice) > 0) {
                    maxPrice = variant.price();
                }
            }
            if (variant.stock() != null) {
                stock += variant.stock();
            }
        }
        ProductResponse product = new ProductResponse(
                base.productId(), base.slug(), base.name(), base.description(),
                base.detailDescription(), base.thumbnail(), base.thumbnailMediaId(),
                base.status(), base.categoryId(), base.categoryName(),
                minPrice, maxPrice, stock, base.createdAt(), base.updatedAt());

        // Phase 2: relation rows that need their own flattened query.
        Map<String, List<VariantAttributeValueResponse>> attributesByVariant =
                variantAttributeValueRepo.findByVariant_Product_ProductId(product.productId()).stream()
                        .map(mapper::toVariantAttributeValueResponse)
                        .collect(Collectors.groupingBy(VariantAttributeValueResponse::variantId));
        List<MediaResponse> mediaResponses = mediaRepo
                .findByProductOrVariantProductId(product.productId()).stream()
                .map(mapper::toMediaResponse)
                .toList();
        Map<String, List<MediaResponse>> mediaByVariant = mediaResponses.stream()
                .filter(media -> media.variantId() != null)
                .collect(Collectors.groupingBy(MediaResponse::variantId));
        MediaResponse thumbnailMedia = mediaResponses.stream()
                .filter(media -> media.variantId() == null)
                .filter(media -> Objects.equals(media.mediaId(), product.thumbnailMediaId()))
                .findFirst()
                .orElse(null);
        List<VariantDetailResponse> variantDetails = variantsById.values().stream()
                .map(variant -> {
                    List<MediaResponse> media =
                            mediaByVariant.getOrDefault(variant.variantId(), List.of());
                    // A product with no real variant choice has no variant-level
                    // media; its thumbnail is the default variant's image.
                    if (media.isEmpty() && variantsById.size() == 1 && thumbnailMedia != null) {
                        media = List.of(thumbnailMedia);
                    }
                    return new VariantDetailResponse(
                            variant.variantId(), variant.sku(), variant.price(),
                            variant.stock(), variant.stockRevision(),
                            attributesByVariant.getOrDefault(variant.variantId(), List.of()),
                            media);
                })
                // The storefront selects variants[0], so keep the default form first.
                .sorted(Comparator.comparingInt(variant ->
                        variant.variantId().equals(product.slug() + "-default")
                                || variant.variantId().equals(product.productId() + "-default") ? 0 : 1))
                .toList();
        PageResponse<ReviewResponse> reviews = reviewService.listForProduct(
                product.productId(), includeHidden, reviewPage);
        return new ProductDetailResponse(
                product, List.copyOf(attributesById.values()), variantDetails, reviews);
    }

    public ProductResponse create(ProductCreateRequest request) {
        // Resolve the category before mapping so a bad categoryId fails with 404
        // before any entity state is built.
        Category category = request.categoryId() == null ? null
                : requireLeafCategory(request.categoryId());

        Product entity = mapper.toProduct(request);
        entity.setName(normalizeName(request.name()));
        entity.setSlug(resolveCreateSlug(request.slug(), entity.getName()));
        entity.setCategory(category);
        if (entity.getStatus() == null) {
            entity.setStatus(ProductStatus.ACTIVE);
        }

        // product_id is PRD_<id>, and the identity id only exists after the
        // insert. @PrePersist assigns a throwaway PRD_<hex> so the NOT NULL
        // column is satisfied, then we rewrite it to the readable form.
        entity = repo.saveAndFlush(entity);
        entity.setProductId("PRD_" + entity.getId());
        // A full-length slug leaves no room for the suffix, and trimming it
        // would collide across products; the unique product id stays unique.
        // The product id is unique forever, unlike a slug that deletion releases.
        String variantId = entity.getProductId() + "-default";
        Variant variant = Variant.builder()
                .variantId(variantId)
                .sku(variantId)
                .price(request.price())
                .stock(request.stock() == null ? 0 : request.stock())
                .product(entity)
                .build();
        // Do not flush here: the product's natural id was just rewritten, and
        // an auto-flush would be rejected before the transaction commits.
        variantRepo.save(variant);
        // The created product now has exactly this variant, so its range is
        // known without the query that would trigger that auto-flush.
        ProductPriceRange range = new ProductPriceRange(entity.getId(),
                request.price(), request.price(), variant.getStock().longValue());
        ProductResponse response = toResponse(repo.save(entity), range);
        cache.bumpAfterCommit(CatalogCacheKeys.PRODUCT_SCOPE, CatalogCacheKeys.VARIANT_SCOPE);
        return response;
    }

    public ProductResponse update(String productId, ProductUpdateRequest request) {
        Product entity = require(productId);
        ProductStatus previousStatus = entity.getStatus();

        mapper.updateProduct(request, entity);
        entity.setStatus(request.status() == null ? previousStatus : request.status());
        if (request.name() != null) {
            entity.setName(normalizeName(request.name()));
        }
        applySlugChange(entity, request.slug());
        if (request.thumbnailMediaId() != null) {
            entity.setThumbnail(resolveThumbnail(entity, request.thumbnailMediaId()));
        }
        if (request.categoryId() != null) {
            entity.setCategory(requireLeafCategory(request.categoryId()));
        }
        // PATCH merge: null categoryId means "not provided", keep existing.
        ProductResponse response = toResponse(repo.save(entity));
        cache.bumpAfterCommit(CatalogCacheKeys.PRODUCT_SCOPE, CatalogCacheKeys.VARIANT_SCOPE);
        return response;
    }

    /**
     * PUT replace semantics: {@code null} categoryId explicitly detaches the
     * product from its category. Scalar nulls still merge (columns are NOT NULL,
     * so true null-wipe is impossible with the current DTO).
     */
    public ProductResponse replace(String productId, ProductUpdateRequest request) {
        Product entity = require(productId);
        ProductStatus previousStatus = entity.getStatus();

        mapper.updateProduct(request, entity);
        entity.setStatus(request.status() == null ? previousStatus : request.status());
        if (request.name() != null) {
            entity.setName(normalizeName(request.name()));
        }
        applySlugChange(entity, request.slug());
        if (request.thumbnailMediaId() != null) {
            entity.setThumbnail(resolveThumbnail(entity, request.thumbnailMediaId()));
        } else {
            entity.setThumbnail(null);
        }
        if (request.categoryId() != null) {
            entity.setCategory(requireLeafCategory(request.categoryId()));
        } else {
            entity.setCategory(null);
        }
        ProductResponse response = toResponse(repo.save(entity));
        cache.bumpAfterCommit(CatalogCacheKeys.PRODUCT_SCOPE, CatalogCacheKeys.VARIANT_SCOPE);
        return response;
    }

    public void delete(String productId) {
        Product entity = require(productId);
        // The row stays for audit, but its public slug is released for reuse.
        entity.setSlug(tombstoneSlug(entity));
        entity.setStatus(ProductStatus.DELETED);
        repo.save(entity);
        cache.bumpAfterCommit(CatalogCacheKeys.PRODUCT_SCOPE, CatalogCacheKeys.VARIANT_SCOPE);
    }

    private Category requireLeafCategory(String categoryId) {
        Category category = categoryRepo.findByCategoryId(categoryId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "category not found: " + categoryId));
        if (categoryRepo.existsByParent_CategoryId(categoryId)) {
            throw new IllegalArgumentException("product category must be a leaf category");
        }
        return category;
    }

    private PageResponse<ProductResponse> toPageResponse(Page<Product> page) {
        Map<Long, ProductPriceRange> ranges = priceRanges(page.getContent());
        List<ProductResponse> content = page.getContent().stream()
                .map(product -> toResponse(product, ranges.get(product.getId())))
                .toList();
        return PageResponse.from(page, content);
    }

    /**
     * Batch-load min/max variant prices for a whole product page.
     */
    private Map<Long, ProductPriceRange> priceRanges(List<Product> products) {
        List<Long> productIds = products.stream()
                .map(Product::getId)
                .filter(Objects::nonNull)
                .toList();
        if (productIds.isEmpty()) {
            return Map.of();
        }
        return variantRepo.findPriceRangesByProductIds(productIds).stream()
                .collect(Collectors.toMap(ProductPriceRange::productId, Function.identity()));
    }

    private ProductResponse toResponse(Product product) {
        return toResponse(product, priceRange(product.getId()));
    }

    private ProductPriceRange priceRange(Long productId) {
        if (productId == null) {
            return null;
        }
        return variantRepo.findPriceRangesByProductIds(List.of(productId)).stream()
                .findFirst()
                .orElse(null);
    }

    private ProductResponse toResponse(Product product, ProductPriceRange range) {
        return mapper.toProductResponse(product,
                range == null ? null : range.minPrice(),
                range == null ? null : range.maxPrice(),
                range == null ? 0 : range.totalStock().intValue());
    }

    private int productStock(String productId) {
        String key = "product:" + productId;
        Integer snapshot = stockSnapshot(key);
        if (snapshot != null) {
            return snapshot;
        }
        int stock = variantRepo.findStockByProductId(productId)
                .map(VariantRepository.ProductStockView::getTotalStock)
                .filter(Objects::nonNull)
                .map(Long::intValue)
                .orElse(0);
        rememberStock(key, stock);
        return stock;
    }

    /** Returns a live snapshot, or null when absent or expired. */
    private StockSnapshot stockSnapshotEntry(String key) {
        StockSnapshot snapshot = stockSnapshots.get(key);
        if (snapshot == null) {
            return null;
        }
        if (System.nanoTime() - snapshot.expiresAtNanos() >= 0) {
            stockSnapshots.remove(key, snapshot);
            return null;
        }
        return snapshot;
    }

    private Integer stockSnapshot(String key) {
        StockSnapshot snapshot = stockSnapshotEntry(key);
        return snapshot == null ? null : snapshot.stock();
    }

    private StockSnapshot rememberStock(String key, int stock) {
        return rememberStock(key, stock, null);
    }

    private StockSnapshot rememberStock(String key, int stock, Long stockRevision) {
        StockSnapshot snapshot = new StockSnapshot(
                stock, stockRevision, System.nanoTime() + STOCK_SNAPSHOT_TTL.toNanos());
        stockSnapshots.put(key, snapshot);
        return snapshot;
    }

    private PageResponse<ProductResponse> scrubProductStock(PageResponse<ProductResponse> page) {
        return newPageResponse(page, page.getContent().stream()
                .map(response -> withStock(response, null))
                .toList());
    }

    private PageResponse<ProductResponse> overlayProductStock(PageResponse<ProductResponse> page) {
        List<String> productIds = page.getContent().stream()
                .map(ProductResponse::productId)
                .filter(Objects::nonNull)
                .toList();
        Map<String, Integer> stockByProduct = new HashMap<>();
        List<String> missing = new ArrayList<>();
        for (String productId : productIds) {
            String key = "product:" + productId;
            Integer snapshot = stockSnapshot(key);
            if (snapshot == null) {
                missing.add(productId);
            } else {
                stockByProduct.put(productId, snapshot);
            }
        }
        if (!missing.isEmpty()) {
            for (VariantRepository.ProductStockView view
                    : variantRepo.findStockByProductIdIn(missing)) {
                int stock = view.getTotalStock() == null ? 0 : view.getTotalStock().intValue();
                stockByProduct.put(view.getProductId(), stock);
                rememberStock("product:" + view.getProductId(), stock);
            }
            // Products without variants are absent from the aggregate and have zero stock.
            for (String productId : missing) {
                stockByProduct.putIfAbsent(productId, 0);
                rememberStock("product:" + productId, stockByProduct.get(productId));
            }
        }
        return newPageResponse(page, page.getContent().stream()
                .map(response -> withStock(response,
                        stockByProduct.getOrDefault(response.productId(), 0)))
                .toList());
    }

    private static PageResponse<ProductResponse> newPageResponse(
            PageResponse<ProductResponse> page, List<ProductResponse> content) {
        return new PageResponse<>(content, page.getPage(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }

    private static ProductResponse withStock(ProductResponse response, Integer stock) {
        return new ProductResponse(response.productId(), response.slug(), response.name(),
                response.description(), response.detailDescription(), response.thumbnail(),
                response.thumbnailMediaId(), response.status(), response.categoryId(),
                response.categoryName(), response.minPrice(), response.maxPrice(), stock,
                response.createdAt(), response.updatedAt());
    }

    private static ProductDetailResponse scrubDetailStock(ProductDetailResponse detail) {
        return new ProductDetailResponse(
                withStock(detail.product(), null),
                detail.attributes(),
                detail.variants().stream()
                        .map(variant -> new VariantDetailResponse(variant.variantId(),
                                variant.sku(), variant.price(), null, null,
                                variant.attributes(), variant.media()))
                        .toList(),
                detail.reviews());
    }

    private ProductDetailResponse overlayDetailStock(ProductDetailResponse detail) {
        List<String> variantIds = detail.variants().stream()
                .map(VariantDetailResponse::variantId)
                .filter(Objects::nonNull)
                .toList();
        if (variantIds.isEmpty()) {
            return new ProductDetailResponse(withStock(detail.product(), 0),
                    detail.attributes(), detail.variants(), detail.reviews());
        }
        Map<String, StockSnapshot> stockByVariant = new HashMap<>();
        List<String> missing = new ArrayList<>();
        for (String variantId : variantIds) {
            String key = "variant:" + variantId;
            StockSnapshot snapshot = stockSnapshotEntry(key);
            if (snapshot == null) {
                missing.add(variantId);
            } else {
                stockByVariant.put(variantId, snapshot);
            }
        }
        if (!missing.isEmpty()) {
            for (VariantRepository.VariantStockView view
                    : variantRepo.findStockByVariantIdIn(missing)) {
                int stock = view.getStock() == null ? 0 : view.getStock();
                stockByVariant.put(view.getVariantId(),
                        rememberStock("variant:" + view.getVariantId(), stock,
                                view.getStockRevision()));
            }
            for (String variantId : missing) {
                stockByVariant.putIfAbsent(variantId,
                        rememberStock("variant:" + variantId, 0, null));
            }
        }
        int totalStock = 0;
        List<VariantDetailResponse> variants = new ArrayList<>(detail.variants().size());
        for (VariantDetailResponse variant : detail.variants()) {
            StockSnapshot live = stockByVariant.get(variant.variantId());
            int stock = live == null ? 0 : live.stock();
            totalStock += stock;
            variants.add(new VariantDetailResponse(variant.variantId(), variant.sku(),
                    variant.price(), stock, live == null ? null : live.stockRevision(),
                    variant.attributes(), variant.media()));
        }
        return new ProductDetailResponse(withStock(detail.product(), totalStock),
                detail.attributes(), variants, detail.reviews());
    }

    private Product require(String productId) {
        return repo.findByProductId(productId)
                .orElseThrow(() -> new ResourceNotFoundException("product not found: " + productId));
    }

    /**
     * Storefront detail lookup: products that are not ACTIVE (DRAFT/INACTIVE)
     * must look identical to missing ones. Soft-deleted rows are already hidden
     * by the entity's SQL restriction.
     */
    private Product requireBySlug(String slug, boolean includeHidden) {
        return repo.findBySlugIgnoreCase(slug)
                .filter(product -> includeHidden || product.getStatus() == ProductStatus.ACTIVE)
                .orElseThrow(() -> new ResourceNotFoundException("product not found: " + slug));
    }

    /**
     * A thumbnail must be an existing, non-deleted media row that belongs to
     * this product, so a product cannot point at another product's image.
     */
    private Media resolveThumbnail(Product product, String mediaId) {
        Media media = mediaRepo.findByMediaId(mediaId)
                .orElseThrow(() -> new ResourceNotFoundException("media not found: " + mediaId));
        if (media.getProduct() == null
                || !Objects.equals(media.getProduct().getId(), product.getId())) {
            throw new ResourceNotFoundException("media not found: " + mediaId);
        }
        return media;
    }

    private String resolveCreateSlug(String rawSlug, String name) {
        if (rawSlug == null || rawSlug.isBlank()) {
            return nextAvailableSlug(BusinessId.slug(name));
        }
        String slug = normalizeExplicitSlug(rawSlug);
        if (repo.countBySlugIncludingDeleted(slug) > 0) {
            throw new DuplicateResourceException("slug already exists: " + slug);
        }
        return slug;
    }

    private void applySlugChange(Product entity, String rawSlug) {
        if (rawSlug == null || rawSlug.isBlank()) {
            return;
        }
        String slug = normalizeExplicitSlug(rawSlug);
        if (slug.equalsIgnoreCase(entity.getSlug())) {
            return;
        }
        if (repo.countBySlugIncludingDeletedAndIdNot(slug, entity.getId()) > 0) {
            throw new DuplicateResourceException("slug already exists: " + slug);
        }
        entity.setSlug(slug);
    }

    /**
     * Replaces the public slug with a unique tombstone so a later product may
     * reuse it. The surrogate id keeps every tombstone distinct.
     */
    private String tombstoneSlug(Product entity) {
        String base = "deleted-" + entity.getId() + "-" + entity.getSlug();
        if (base.length() > MAX_SLUG_LENGTH) {
            base = base.substring(0, MAX_SLUG_LENGTH);
        }
        base = base.replaceAll("-+$", "");
        String candidate = base;
        int suffix = 2;
        while (repo.countBySlugIncludingDeleted(candidate) > 0) {
            candidate = withSuffix(base, suffix++);
        }
        return candidate;
    }

    /**
     * Auto-generated slugs must not collide with rows that still hold a slug.
     */
    private String nextAvailableSlug(String base) {
        String candidate = base;
        int suffix = 2;
        if (RESERVED_SLUGS.contains(candidate)) {
            candidate = withSuffix(base, suffix++);
        }
        while (repo.countBySlugIncludingDeleted(candidate) > 0) {
            candidate = withSuffix(base, suffix++);
        }
        return candidate;
    }

    /**
     * Appends {@code -<suffix>} while keeping the slug within the column width,
     * so a long auto-generated base slug cannot overflow product_slug when it
     * collides.
     */
    private static String withSuffix(String base, int suffix) {
        String suffixText = "-" + suffix;
        int maxBase = MAX_SLUG_LENGTH - suffixText.length();
        String trimmed = base.length() > maxBase ? base.substring(0, maxBase) : base;
        trimmed = trimmed.replaceAll("-+$", "");
        return trimmed + suffixText;
    }

    private static String normalizeExplicitSlug(String raw) {
        String slug = raw.strip().toLowerCase(Locale.ROOT);
        if (!SLUG_PATTERN.matcher(slug).matches()) {
            throw new IllegalArgumentException(
                    "slug must contain only lowercase letters, digits and single dashes: " + raw);
        }
        if (slug.length() > MAX_SLUG_LENGTH) {
            throw new IllegalArgumentException(
                    "slug must be at most " + MAX_SLUG_LENGTH + " characters: " + raw);
        }
        if (RESERVED_SLUGS.contains(slug)) {
            throw new IllegalArgumentException("slug is reserved: " + slug);
        }
        return slug;
    }

    /**
     * Names are display-only (not unique, not used as a key), so the only
     * cleanup is trimming and collapsing internal whitespace.
     */
    private static String normalizeName(String raw) {
        String name = raw.strip().replaceAll("\\s+", " ");
        if (name.isEmpty()) {
            throw new IllegalArgumentException("product name must not be blank");
        }
        return name;
    }

    private static void validatePriceRange(ProductFilter filter) {
        if (filter.minPrice() != null && filter.minPrice().signum() < 0) {
            throw new IllegalArgumentException("min_price must be greater than or equal to 0");
        }
        if (filter.maxPrice() != null && filter.maxPrice().signum() < 0) {
            throw new IllegalArgumentException("max_price must be greater than or equal to 0");
        }
        if (filter.minPrice() != null && filter.maxPrice() != null
                && filter.minPrice().compareTo(filter.maxPrice()) > 0) {
            throw new IllegalArgumentException("min_price must be less than or equal to max_price");
        }
    }

    private static Pageable withoutSort(Pageable pageable) {
        if (pageable == null || pageable.isUnpaged()) {
            return Pageable.unpaged();
        }
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());
    }
}
