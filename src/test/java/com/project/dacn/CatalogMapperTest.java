package com.project.dacn;

import com.project.dacn.common.constant.ProductStatus;
import com.project.dacn.dto.request.catalog.AttributeValueCreateRequest;
import com.project.dacn.dto.request.catalog.MediaCreateRequest;
import com.project.dacn.dto.request.catalog.ProductCreateRequest;
import com.project.dacn.dto.response.catalog.ProductResponse;
import com.project.dacn.entity.catalog.Media;
import com.project.dacn.entity.catalog.Product;
import com.project.dacn.mapper.catalog.CatalogMapper;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CatalogMapperTest {

    private final CatalogMapper mapper = Mappers.getMapper(CatalogMapper.class);

    @Test
    void variantResponseUsesAuthoritativeRevisionAndUpdateDoesNotMapExpectedRevision() {
        var variant = com.project.dacn.entity.catalog.Variant.builder().variantId("v")
                .sku("old").price(BigDecimal.TEN).stock(7).stockRevision(9).build();
        assertThat(mapper.toVariantResponse(variant).stockRevision()).isEqualTo(9L);
        mapper.updateVariant(new com.project.dacn.dto.request.catalog.VariantUpdateRequest(
                "new", null, null, 0L), variant);
        assertThat(variant.getSku()).isEqualTo("new");
        assertThat(variant.getStock()).isEqualTo(7);
        assertThat(variant.getStockRevision()).isEqualTo(9L);
    }

    @Test
    void productCreateIgnoresBusinessIdAndCategory() {
        assertThat(mapper.toProduct(
                new ProductCreateRequest("P", "d", "detail", "cat-1", null, null,
                        new BigDecimal("10000"), 0)).getProductId())
                .isNull();
    }

    @Test
    void productCreateKeepsDraftStatus() {
        Product product = mapper.toProduct(
                new ProductCreateRequest("P", "d", null, null, null, ProductStatus.DRAFT,
                        new BigDecimal("10000"), 0));

        assertThat(product.getStatus()).isEqualTo(ProductStatus.DRAFT);
    }

    @Test
    void productCreateKeepsInactiveStatus() {
        Product product = mapper.toProduct(
                new ProductCreateRequest("P", "d", null, null, null, ProductStatus.INACTIVE,
                        new BigDecimal("10000"), 0));

        assertThat(product.getStatus()).isEqualTo(ProductStatus.INACTIVE);
    }

    @Test
    void productResponseCarriesVariantPriceRange() {
        Product product = Product.builder()
                .productId("PRD_1").name("P").description("d").build();

        ProductResponse response = mapper.toProductResponse(
                product, new BigDecimal("179000"), new BigDecimal("199000"), 12);

        assertThat(response.minPrice()).isEqualByComparingTo("179000");
        assertThat(response.maxPrice()).isEqualByComparingTo("199000");
        assertThat(response.stock()).isEqualTo(12);
    }

    @Test
    void mediaRequiresExactlyOneTarget() {
        assertThatThrownBy(() -> mapper.toMedia(new MediaCreateRequest("u", "p-1", "v-1")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mapper.toMedia(new MediaCreateRequest("u", null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        Media media = mapper.toMedia(new MediaCreateRequest("u", "p-1", null));
        assertThat(media.getMediaId()).isNull();
    }

    @Test
    void blankAttributeValueRejected() {
        assertThatThrownBy(() -> mapper.toAttributeValue(new AttributeValueCreateRequest("a-1", "  ")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
