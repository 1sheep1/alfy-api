package com.alfy.api.service;

import com.alfy.api.common.ErrorCode;
import com.alfy.api.dto.AdminProductResponse;
import com.alfy.api.dto.AdminProductUpsertRequest;
import com.alfy.api.entity.ApplicationScene;
import com.alfy.api.entity.Product;
import com.alfy.api.entity.ProductCategory;
import com.alfy.api.entity.ProductSceneRel;
import com.alfy.api.exception.BusinessException;
import com.alfy.api.mapper.ApplicationSceneMapper;
import com.alfy.api.mapper.ProductCategoryMapper;
import com.alfy.api.mapper.ProductMapper;
import com.alfy.api.mapper.ProductSceneRelMapper;
import com.alfy.api.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AdminProductService {

    private static final Pattern SLUG = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");
    private static final Set<String> STATUS = Set.of("DRAFT", "PUBLISHED", "OFFLINE");

    private final ProductMapper mapper;
    private final ProductCategoryMapper categoryMapper;
    private final ApplicationSceneMapper sceneMapper;
    private final ProductSceneRelMapper relationMapper;
    private final AdminOperationLogService logs;
    private final HtmlSanitizer sanitizer;
    private final ObjectMapper json;

    public Page<AdminProductResponse> list(String status, Long categoryId, String keyword, long page, long size) {
        if (status != null && !status.isBlank() && !STATUS.contains(status)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的产品状态");
        }
        Page<Product> result = mapper.selectPage(
                new Page<>(page, size),
                new LambdaQueryWrapper<Product>()
                        .eq(status != null && !status.isBlank(), Product::getStatus, status)
                        .eq(categoryId != null, Product::getCategoryId, categoryId)
                        .and(keyword != null && !keyword.isBlank(), q -> q
                                .like(Product::getName, keyword)
                                .or().like(Product::getSlug, keyword))
                        .orderByDesc(Product::getIsFeatured)
                        .orderByAsc(Product::getSortOrder)
        );
        Page<AdminProductResponse> out = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        Map<Long, List<Long>> scenesByProduct = scenesByProducts(result.getRecords());
        out.setRecords(result.getRecords().stream()
                .map(item -> toResponse(item, scenesByProduct.getOrDefault(item.getId(), List.of())))
                .toList());
        return out;
    }

    public AdminProductResponse get(Long id) {
        return toResponse(require(id));
    }

    @Transactional
    public AdminProductResponse create(AdminProductUpsertRequest request, AdminPrincipal principal) {
        validate(request, null);
        Product product = new Product();
        apply(product, request);
        product.setStatus("DRAFT");
        mapper.insert(product);
        replaceScenes(product.getId(), request.sceneIds());
        logs.record(principal.id(), "CREATE", "PRODUCT", product.getId(), "创建产品草稿");
        return get(product.getId());
    }

    @Transactional
    public AdminProductResponse update(Long id, AdminProductUpsertRequest request, AdminPrincipal principal) {
        Product product = require(id);
        assertVersion(request.version(), product.getVersion());
        validate(request, id);
        apply(product, request);
        if (mapper.updateById(product) != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "产品已被其他管理员修改");
        }
        replaceScenes(id, request.sceneIds());
        logs.record(principal.id(), "UPDATE", "PRODUCT", id, "更新产品");
        return get(id);
    }

    @Transactional
    public AdminProductResponse publish(Long id, AdminPrincipal principal) {
        Product product = require(id);
        ProductCategory category = categoryMapper.selectById(product.getCategoryId());
        if (product.getName() == null || product.getName().isBlank()
                || product.getSlug() == null || product.getSlug().isBlank()
                || product.getSummary() == null || product.getSummary().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "发布前必须填写名称、slug 和摘要");
        }
        if (category == null || !Integer.valueOf(1).equals(category.getStatus())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "发布产品前，所属分类必须启用");
        }
        product.setStatus("PUBLISHED");
        if (product.getPublishedAt() == null) {
            product.setPublishedAt(LocalDateTime.now());
        }
        mapper.updateById(product);
        logs.record(principal.id(), "PUBLISH", "PRODUCT", id, "发布产品");
        return get(id);
    }

    @Transactional
    public AdminProductResponse offline(Long id, AdminPrincipal principal) {
        Product product = require(id);
        product.setStatus("OFFLINE");
        mapper.updateById(product);
        logs.record(principal.id(), "OFFLINE", "PRODUCT", id, "下线产品");
        return get(id);
    }

    @Transactional
    public void delete(Long id, AdminPrincipal principal) {
        require(id);
        mapper.deleteById(id);
        relationMapper.delete(new LambdaQueryWrapper<ProductSceneRel>().eq(ProductSceneRel::getProductId, id));
        logs.record(principal.id(), "DELETE", "PRODUCT", id, "软删除产品");
    }

    private void validate(AdminProductUpsertRequest request, Long currentId) {
        if (!SLUG.matcher(request.slug().trim()).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "slug 仅支持小写字母、数字和连字符");
        }
        if (categoryMapper.selectById(request.categoryId()) == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "产品分类不存在");
        }
        Product other = mapper.selectOne(new LambdaQueryWrapper<Product>()
                .eq(Product::getSlug, request.slug().trim()));
        if (other != null && !other.getId().equals(currentId)) {
            throw new BusinessException(ErrorCode.CONFLICT, "slug 已被其他产品使用");
        }
        Set<Long> ids = request.sceneIds() == null ? Set.of() : new LinkedHashSet<>(request.sceneIds());
        if (!ids.isEmpty() && (ids.size() != request.sceneIds().size()
                || sceneMapper.selectCount(new LambdaQueryWrapper<ApplicationScene>()
                .in(ApplicationScene::getId, ids)) != ids.size())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "关联场景不存在或重复");
        }
    }

    private void apply(Product product, AdminProductUpsertRequest request) {
        product.setCategoryId(request.categoryId());
        product.setName(request.name().trim());
        product.setSlug(request.slug().trim());
        product.setSummary(request.summary());
        String html = sanitizer.clean(request.contentHtml());
        product.setContentHtml(html);
        product.setContentText(request.contentText() == null ? sanitizer.toPlainText(html) : request.contentText());
        product.setCoverMediaId(request.coverMediaId());
        try {
            product.setFeaturesJson(json.writeValueAsString(request.features() == null ? List.of() : request.features()));
            product.setSpecificationsJson(request.specifications() == null
                    ? null : json.writeValueAsString(request.specifications()));
        } catch (Exception exception) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "产品结构化字段格式错误");
        }
        product.setIsFeatured(Boolean.TRUE.equals(request.featured()) ? 1 : 0);
        product.setSortOrder(request.sortOrder() == null ? 0 : request.sortOrder());
        product.setSeoTitle(request.seoTitle());
        product.setSeoDescription(request.seoDescription());
        product.setSeoKeywords(request.seoKeywords());
    }

    private void replaceScenes(Long productId, List<Long> ids) {
        relationMapper.delete(new LambdaQueryWrapper<ProductSceneRel>().eq(ProductSceneRel::getProductId, productId));
        if (ids == null) {
            return;
        }
        int order = 0;
        for (Long sceneId : new LinkedHashSet<>(ids)) {
            ProductSceneRel relation = new ProductSceneRel();
            relation.setProductId(productId);
            relation.setSceneId(sceneId);
            relation.setSortOrder(order++);
            relationMapper.insert(relation);
        }
    }

    private List<Long> scenes(Long id) {
        return relationMapper.selectList(new LambdaQueryWrapper<ProductSceneRel>()
                        .eq(ProductSceneRel::getProductId, id)
                        .orderByAsc(ProductSceneRel::getSortOrder))
                .stream()
                .map(ProductSceneRel::getSceneId)
                .collect(Collectors.toList());
    }

    private Map<Long, List<Long>> scenesByProducts(List<Product> products) {
        if (products.isEmpty()) {
            return Map.of();
        }
        Set<Long> ids = products.stream().map(Product::getId).collect(Collectors.toSet());
        Map<Long, List<Long>> map = new HashMap<>();
        for (ProductSceneRel rel : relationMapper.selectList(new LambdaQueryWrapper<ProductSceneRel>()
                .in(ProductSceneRel::getProductId, ids)
                .orderByAsc(ProductSceneRel::getSortOrder))) {
            map.computeIfAbsent(rel.getProductId(), k -> new ArrayList<>()).add(rel.getSceneId());
        }
        return map;
    }

    private List<String> features(String value) {
        try {
            return value == null ? List.of() : json.readValue(value, new TypeReference<>() { });
        } catch (Exception exception) {
            return List.of();
        }
    }

    private void assertVersion(Long wanted, Long actual) {
        if (wanted == null || !wanted.equals(actual)) {
            throw new BusinessException(ErrorCode.CONFLICT, "产品已被其他管理员修改，请刷新后重试");
        }
    }

    private Product require(Long id) {
        Product product = mapper.selectById(id);
        if (product == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "产品不存在");
        }
        return product;
    }

    private AdminProductResponse toResponse(Product product) {
        return toResponse(product, scenes(product.getId()));
    }

    private AdminProductResponse toResponse(Product product, List<Long> sceneIds) {
        JsonNode spec = null;
        try {
            if (product.getSpecificationsJson() != null) {
                spec = json.readTree(product.getSpecificationsJson());
            }
        } catch (Exception ignored) {
            spec = null;
        }
        return new AdminProductResponse(
                product.getId(),
                product.getCategoryId(),
                product.getName(),
                product.getSlug(),
                product.getSummary(),
                product.getContentHtml(),
                product.getContentText(),
                product.getCoverMediaId(),
                features(product.getFeaturesJson()),
                spec,
                Integer.valueOf(1).equals(product.getIsFeatured()),
                product.getSortOrder(),
                product.getStatus(),
                product.getSeoTitle(),
                product.getSeoDescription(),
                product.getSeoKeywords(),
                product.getPublishedAt(),
                product.getVersion(),
                sceneIds
        );
    }
}
