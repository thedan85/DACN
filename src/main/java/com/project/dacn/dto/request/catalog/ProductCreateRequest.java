package com.project.dacn.dto.request.catalog;

import com.project.dacn.common.constant.ProductStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record ProductCreateRequest(
        @NotBlank @Size(max = 255) String name,
        @NotBlank String description,
        String detailDescription,
        String categoryId,
        @Size(max = 255) String slug,
        ProductStatus status,
        @NotNull @PositiveOrZero BigDecimal price,
        @PositiveOrZero Integer stock) {
}
