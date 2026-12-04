package com.project.dacn.repository.catalog;

import com.project.dacn.entity.catalog.Category;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CategoryRepository extends JpaRepository<Category, Long> {
    Optional<Category> findByCategoryId(String categoryId);

    Optional<Category> findBySlug(String slug);

    boolean existsByParent_CategoryId(String categoryId);

    List<Category> findByDeletedFalse();

    Page<Category> findByDeletedFalse(Pageable pageable);
}
