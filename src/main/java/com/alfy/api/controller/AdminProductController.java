package com.alfy.api.controller;

import com.alfy.api.common.ApiResponse;
import com.alfy.api.common.PageResponse;
import com.alfy.api.dto.AdminProductResponse;
import com.alfy.api.dto.AdminProductUpsertRequest;
import com.alfy.api.security.AdminPrincipal;
import com.alfy.api.service.AdminProductService;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/products")
@RequiredArgsConstructor
public class AdminProductController {

    private final AdminProductService service;

    @GetMapping
    public ApiResponse<PageResponse<AdminProductResponse>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") @Min(1) long page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) long size
    ) {
        Page<AdminProductResponse> result = service.list(status, categoryId, keyword, page, size);
        return ApiResponse.success(PageResponse.from(result));
    }

    @GetMapping("/{id}")
    public ApiResponse<AdminProductResponse> get(@PathVariable @Min(1) Long id) {
        return ApiResponse.success(service.get(id));
    }

    @PostMapping
    public ApiResponse<AdminProductResponse> create(
            @Valid @RequestBody AdminProductUpsertRequest request,
            @AuthenticationPrincipal AdminPrincipal principal
    ) {
        return ApiResponse.success(service.create(request, principal));
    }

    @PutMapping("/{id}")
    public ApiResponse<AdminProductResponse> update(
            @PathVariable @Min(1) Long id,
            @Valid @RequestBody AdminProductUpsertRequest request,
            @AuthenticationPrincipal AdminPrincipal principal
    ) {
        return ApiResponse.success(service.update(id, request, principal));
    }

    @PostMapping("/{id}/publish")
    public ApiResponse<AdminProductResponse> publish(
            @PathVariable @Min(1) Long id,
            @AuthenticationPrincipal AdminPrincipal principal
    ) {
        return ApiResponse.success(service.publish(id, principal));
    }

    @PostMapping("/{id}/offline")
    public ApiResponse<AdminProductResponse> offline(
            @PathVariable @Min(1) Long id,
            @AuthenticationPrincipal AdminPrincipal principal
    ) {
        return ApiResponse.success(service.offline(id, principal));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(
            @PathVariable @Min(1) Long id,
            @AuthenticationPrincipal AdminPrincipal principal
    ) {
        service.delete(id, principal);
        return ApiResponse.success();
    }
}
