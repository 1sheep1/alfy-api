package com.alfy.api.service;

import com.alfy.api.common.ErrorCode;
import com.alfy.api.dto.AdminCaseHomeOrderRequest;
import com.alfy.api.dto.AdminCaseResponse;
import com.alfy.api.dto.AdminCaseUpsertRequest;
import com.alfy.api.entity.ApplicationScene;
import com.alfy.api.entity.CaseCategory;
import com.alfy.api.entity.CaseProject;
import com.alfy.api.entity.CaseSceneRel;
import com.alfy.api.entity.Product;
import com.alfy.api.entity.ProductCaseRel;
import com.alfy.api.exception.BusinessException;
import com.alfy.api.mapper.ApplicationSceneMapper;
import com.alfy.api.mapper.CaseCategoryMapper;
import com.alfy.api.mapper.CaseProjectMapper;
import com.alfy.api.mapper.CaseSceneRelMapper;
import com.alfy.api.mapper.ProductCaseRelMapper;
import com.alfy.api.mapper.ProductMapper;
import com.alfy.api.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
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
public class AdminCaseService {

    private static final Pattern SLUG_PATTERN = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");
    private static final String PUBLISHED = "PUBLISHED";
    private static final Set<String> VALID_STATUSES = Set.of("DRAFT", "PUBLISHED", "OFFLINE");

    private final CaseProjectMapper caseProjectMapper;
    private final CaseCategoryMapper caseCategoryMapper;
    private final ApplicationSceneMapper applicationSceneMapper;
    private final CaseSceneRelMapper caseSceneRelMapper;
    private final ProductMapper productMapper;
    private final ProductCaseRelMapper productCaseRelMapper;
    private final AdminOperationLogService operationLogService;
    private final HtmlSanitizer htmlSanitizer;

    public Page<AdminCaseResponse> list(
            String status,
            Long categoryId,
            Long sceneId,
            String keyword,
            long page,
            long size
    ) {
        if (status != null && !status.isBlank() && !VALID_STATUSES.contains(status)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "不支持的案例状态");
        }
        Set<Long> sceneCaseIds = sceneId == null
                ? null
                : caseSceneRelMapper.selectList(
                                new LambdaQueryWrapper<CaseSceneRel>().eq(CaseSceneRel::getSceneId, sceneId))
                        .stream()
                        .map(CaseSceneRel::getCaseId)
                        .collect(Collectors.toSet());
        Page<CaseProject> result = caseProjectMapper.selectPage(
                new Page<>(page, size),
                new LambdaQueryWrapper<CaseProject>()
                        .eq(status != null && !status.isBlank(), CaseProject::getStatus, status)
                        .eq(categoryId != null, CaseProject::getCategoryId, categoryId)
                        .in(sceneCaseIds != null && !sceneCaseIds.isEmpty(), CaseProject::getId, sceneCaseIds)
                        .eq(sceneCaseIds != null && sceneCaseIds.isEmpty(), CaseProject::getId, -1L)
                        .and(keyword != null && !keyword.isBlank(), q -> q
                                .like(CaseProject::getTitle, keyword)
                                .or().like(CaseProject::getSlug, keyword))
                        .orderByDesc(CaseProject::getIsFeatured)
                        .orderByAsc(CaseProject::getSortOrder)
                        .orderByDesc(CaseProject::getUpdatedAt)
        );
        Page<AdminCaseResponse> response = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        List<CaseProject> records = result.getRecords();
        Map<Long, List<Long>> productsByCase = productIdsByCases(records);
        Map<Long, List<Long>> scenesByCase = sceneIdsByCases(records);
        response.setRecords(records.stream()
                .map(item -> toResponse(
                        item,
                        productsByCase.getOrDefault(item.getId(), List.of()),
                        scenesByCase.getOrDefault(
                                item.getId(),
                                item.getSceneId() == null ? List.of() : List.of(item.getSceneId())
                        )
                ))
                .toList());
        return response;
    }

    public AdminCaseResponse get(Long id) {
        return toResponse(require(id));
    }

    @Transactional
    public AdminCaseResponse create(AdminCaseUpsertRequest request, AdminPrincipal principal) {
        Long categoryId = validate(request, null);
        CaseProject item = new CaseProject();
        apply(item, request, categoryId);
        item.setStatus("DRAFT");
        caseProjectMapper.insert(item);
        if (Integer.valueOf(1).equals(item.getHomePinned())) {
            clearOtherHomePinned(item.getId());
        }
        replaceProducts(item.getId(), request.productIds());
        replaceScenes(item.getId(), requestedSceneIds(request));
        operationLogService.record(principal.id(), "CREATE", "CASE_PROJECT", item.getId(), "创建案例草稿");
        return get(item.getId());
    }

    @Transactional
    public AdminCaseResponse update(Long id, AdminCaseUpsertRequest request, AdminPrincipal principal) {
        CaseProject item = require(id);
        assertVersion(request.version(), item.getVersion());
        Long categoryId = validate(request, id);
        if (Boolean.TRUE.equals(request.homePinned())) {
            clearOtherHomePinned(id);
        }
        apply(item, request, categoryId);
        if (caseProjectMapper.updateById(item) != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "案例已被其他管理员修改");
        }
        replaceProducts(id, request.productIds());
        replaceScenes(id, requestedSceneIds(request));
        operationLogService.record(principal.id(), "UPDATE", "CASE_PROJECT", id, "更新案例");
        return get(id);
    }

    @Transactional
    public AdminCaseResponse publish(Long id, AdminPrincipal principal) {
        CaseProject item = require(id);
        if (item.getTitle() == null || item.getTitle().isBlank()
                || item.getSlug() == null || item.getSlug().isBlank()
                || item.getSummary() == null || item.getSummary().isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "发布前必须填写标题、slug 和摘要");
        }
        CaseCategory category = caseCategoryMapper.selectById(item.getCategoryId());
        if (category == null || !Integer.valueOf(1).equals(category.getStatus())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "发布案例前，所属案例分类必须已启用");
        }
        item.setStatus(PUBLISHED);
        if (item.getPublishedAt() == null) {
            item.setPublishedAt(LocalDateTime.now());
        }
        caseProjectMapper.updateById(item);
        operationLogService.record(principal.id(), "PUBLISH", "CASE_PROJECT", id, "发布案例");
        return get(id);
    }

    @Transactional
    public AdminCaseResponse offline(Long id, AdminPrincipal principal) {
        CaseProject item = require(id);
        item.setStatus("OFFLINE");
        caseProjectMapper.updateById(item);
        operationLogService.record(principal.id(), "OFFLINE", "CASE_PROJECT", id, "下线案例");
        return get(id);
    }

    @Transactional
    public void delete(Long id, AdminPrincipal principal) {
        require(id);
        caseProjectMapper.deleteById(id);
        productCaseRelMapper.delete(new LambdaQueryWrapper<ProductCaseRel>().eq(ProductCaseRel::getCaseId, id));
        caseSceneRelMapper.delete(new LambdaQueryWrapper<CaseSceneRel>().eq(CaseSceneRel::getCaseId, id));
        operationLogService.record(principal.id(), "DELETE", "CASE_PROJECT", id, "软删除案例");
    }

    @Transactional
    public AdminCaseResponse updateHomeDisplay(Long id, boolean visible, AdminPrincipal principal) {
        CaseProject item = require(id);
        item.setIsFeatured(visible ? 1 : 0);
        if (!visible) {
            item.setHomePinned(0);
        }
        caseProjectMapper.updateById(item);
        operationLogService.record(
                principal.id(),
                "UPDATE_HOME_DISPLAY",
                "CASE_PROJECT",
                id,
                visible ? "加入首页展示" : "移出首页展示"
        );
        return get(id);
    }

    @Transactional
    public AdminCaseResponse updateHomePinned(Long id, boolean pinned, AdminPrincipal principal) {
        CaseProject item = require(id);
        if (pinned && !PUBLISHED.equals(item.getStatus())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "已发布案例才能设为首页置顶");
        }
        if (pinned) {
            clearOtherHomePinned(id);
            item.setIsFeatured(1);
        }
        item.setHomePinned(pinned ? 1 : 0);
        caseProjectMapper.updateById(item);
        operationLogService.record(
                principal.id(),
                "UPDATE_HOME_PINNED",
                "CASE_PROJECT",
                id,
                pinned ? "设为首页置顶" : "取消首页置顶"
        );
        return get(id);
    }

    @Transactional
    public void updateHomeOrder(AdminCaseHomeOrderRequest request, AdminPrincipal principal) {
        List<Long> ids = request.items().stream().map(AdminCaseHomeOrderRequest.Item::id).toList();
        Set<Long> uniqueIds = new LinkedHashSet<>(ids);
        if (uniqueIds.size() != ids.size()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "首页排序包含重复案例");
        }
        Map<Long, CaseProject> cases = caseProjectMapper.selectBatchIds(uniqueIds).stream()
                .collect(Collectors.toMap(CaseProject::getId, item -> item));
        if (cases.size() != uniqueIds.size()) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "首页排序包含不存在的案例");
        }
        for (AdminCaseHomeOrderRequest.Item entry : request.items()) {
            CaseProject item = cases.get(entry.id());
            if (!PUBLISHED.equals(item.getStatus()) || !Integer.valueOf(1).equals(item.getIsFeatured())) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "只能排序已发布且在首页展示的案例");
            }
            caseProjectMapper.update(null, new LambdaUpdateWrapper<CaseProject>()
                    .eq(CaseProject::getId, entry.id())
                    .set(CaseProject::getSortOrder, entry.sortOrder()));
        }
        operationLogService.record(principal.id(), "UPDATE_HOME_ORDER", "CASE_PROJECT", null, "更新首页案例排序");
    }

    private Long validate(AdminCaseUpsertRequest request, Long currentId) {
        if (!SLUG_PATTERN.matcher(request.slug().trim()).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "slug 仅支持小写字母、数字和连字符");
        }
        Long categoryId = resolveCategoryId(request);
        if (caseCategoryMapper.selectById(categoryId) == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "所属案例分类不存在");
        }
        CaseProject duplicate = caseProjectMapper.selectOne(new LambdaQueryWrapper<CaseProject>()
                .eq(CaseProject::getSlug, request.slug().trim()));
        if (duplicate != null && !duplicate.getId().equals(currentId)) {
            throw new BusinessException(ErrorCode.CONFLICT, "slug 已被其他案例使用");
        }
        Set<Long> productIds = request.productIds() == null ? Set.of() : new LinkedHashSet<>(request.productIds());
        if (request.productIds() != null && (productIds.size() != request.productIds().size()
                || (!productIds.isEmpty() && productMapper.selectCount(
                new LambdaQueryWrapper<Product>().in(Product::getId, productIds)) != productIds.size()))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "关联产品不存在或重复");
        }
        List<Long> requestedScenes = requestedSceneIds(request);
        Set<Long> sceneIds = new LinkedHashSet<>(requestedScenes);
        if (sceneIds.size() != requestedScenes.size()
                || (!sceneIds.isEmpty() && applicationSceneMapper.selectCount(
                new LambdaQueryWrapper<ApplicationScene>().in(ApplicationScene::getId, sceneIds)) != sceneIds.size())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "关联应用场景不存在或重复");
        }
        return categoryId;
    }

    private void apply(CaseProject item, AdminCaseUpsertRequest request, Long categoryId) {
        List<Long> sceneIds = requestedSceneIds(request);
        item.setCategoryId(categoryId);
        item.setSceneId(sceneIds.isEmpty() ? null : sceneIds.get(0));
        item.setTitle(request.title().trim());
        item.setSlug(request.slug().trim());
        item.setClientName(request.clientName());
        item.setLocation(request.location());
        item.setSummary(request.summary());
        item.setBackground(request.background());
        item.setCustomerNeed(request.customerNeed());
        item.setSolution(request.solution());
        item.setImplementation(request.implementation());
        item.setResultSummary(request.resultSummary());
        item.setContentHtml(htmlSanitizer.clean(request.contentHtml()));
        item.setCoverMediaId(request.coverMediaId());
        item.setIsFeatured(Boolean.TRUE.equals(request.featured()) ? 1 : 0);
        if (request.homePinned() != null) {
            item.setHomePinned(Boolean.TRUE.equals(request.homePinned()) ? 1 : 0);
        }
        item.setSortOrder(request.sortOrder() == null ? 0 : request.sortOrder());
        item.setSeoTitle(request.seoTitle());
        item.setSeoDescription(request.seoDescription());
        item.setSeoKeywords(request.seoKeywords());
    }

    private void clearOtherHomePinned(Long currentId) {
        caseProjectMapper.update(null, new LambdaUpdateWrapper<CaseProject>()
                .set(CaseProject::getHomePinned, 0)
                .eq(CaseProject::getHomePinned, 1)
                .ne(CaseProject::getId, currentId));
    }

    private void replaceProducts(Long caseId, List<Long> ids) {
        productCaseRelMapper.delete(new LambdaQueryWrapper<ProductCaseRel>().eq(ProductCaseRel::getCaseId, caseId));
        if (ids == null) {
            return;
        }
        int order = 0;
        for (Long productId : new LinkedHashSet<>(ids)) {
            ProductCaseRel rel = new ProductCaseRel();
            rel.setCaseId(caseId);
            rel.setProductId(productId);
            rel.setSortOrder(order++);
            productCaseRelMapper.insert(rel);
        }
    }

    private void replaceScenes(Long caseId, List<Long> ids) {
        caseSceneRelMapper.delete(new LambdaQueryWrapper<CaseSceneRel>().eq(CaseSceneRel::getCaseId, caseId));
        int order = 0;
        for (Long sceneId : new LinkedHashSet<>(ids)) {
            CaseSceneRel rel = new CaseSceneRel();
            rel.setCaseId(caseId);
            rel.setSceneId(sceneId);
            rel.setSortOrder(order++);
            caseSceneRelMapper.insert(rel);
        }
    }

    private List<Long> productIds(Long caseId) {
        return productCaseRelMapper.selectList(new LambdaQueryWrapper<ProductCaseRel>()
                        .eq(ProductCaseRel::getCaseId, caseId)
                        .orderByAsc(ProductCaseRel::getSortOrder))
                .stream()
                .map(ProductCaseRel::getProductId)
                .collect(Collectors.toList());
    }

    private List<Long> sceneIds(Long caseId, Long legacySceneId) {
        List<Long> ids = caseSceneRelMapper.selectList(new LambdaQueryWrapper<CaseSceneRel>()
                        .eq(CaseSceneRel::getCaseId, caseId)
                        .orderByAsc(CaseSceneRel::getSortOrder))
                .stream()
                .map(CaseSceneRel::getSceneId)
                .toList();
        return ids.isEmpty() && legacySceneId != null ? List.of(legacySceneId) : ids;
    }

    private Map<Long, List<Long>> productIdsByCases(List<CaseProject> cases) {
        if (cases.isEmpty()) {
            return Map.of();
        }
        Set<Long> caseIds = cases.stream().map(CaseProject::getId).collect(Collectors.toSet());
        Map<Long, List<Long>> result = new HashMap<>();
        for (ProductCaseRel rel : productCaseRelMapper.selectList(new LambdaQueryWrapper<ProductCaseRel>()
                .in(ProductCaseRel::getCaseId, caseIds)
                .orderByAsc(ProductCaseRel::getSortOrder))) {
            result.computeIfAbsent(rel.getCaseId(), ignored -> new ArrayList<>()).add(rel.getProductId());
        }
        return result;
    }

    private Map<Long, List<Long>> sceneIdsByCases(List<CaseProject> cases) {
        if (cases.isEmpty()) {
            return Map.of();
        }
        Set<Long> caseIds = cases.stream().map(CaseProject::getId).collect(Collectors.toSet());
        Map<Long, List<Long>> result = new HashMap<>();
        for (CaseSceneRel rel : caseSceneRelMapper.selectList(new LambdaQueryWrapper<CaseSceneRel>()
                .in(CaseSceneRel::getCaseId, caseIds)
                .orderByAsc(CaseSceneRel::getSortOrder))) {
            result.computeIfAbsent(rel.getCaseId(), ignored -> new ArrayList<>()).add(rel.getSceneId());
        }
        return result;
    }

    private List<Long> requestedSceneIds(AdminCaseUpsertRequest request) {
        if (request.sceneIds() != null) {
            return request.sceneIds();
        }
        return request.sceneId() == null ? List.of() : List.of(request.sceneId());
    }

    private Long resolveCategoryId(AdminCaseUpsertRequest request) {
        if (request.categoryId() != null) {
            return request.categoryId();
        }
        if (request.sceneId() == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "请选择案例分类");
        }
        ApplicationScene scene = applicationSceneMapper.selectById(request.sceneId());
        if (scene == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "所属应用场景不存在");
        }
        CaseCategory category = caseCategoryMapper.selectOne(new LambdaQueryWrapper<CaseCategory>()
                .eq(CaseCategory::getSlug, scene.getSlug()));
        if (category == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "旧场景尚未迁移为案例分类");
        }
        return category.getId();
    }

    private void assertVersion(Long requested, Long actual) {
        if (requested == null || !requested.equals(actual)) {
            throw new BusinessException(ErrorCode.CONFLICT, "案例已被其他管理员修改，请刷新后重试");
        }
    }

    private CaseProject require(Long id) {
        CaseProject item = caseProjectMapper.selectById(id);
        if (item == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "案例不存在");
        }
        return item;
    }

    private AdminCaseResponse toResponse(CaseProject item) {
        return toResponse(item, productIds(item.getId()), sceneIds(item.getId(), item.getSceneId()));
    }

    private AdminCaseResponse toResponse(CaseProject item, List<Long> products, List<Long> scenes) {
        return new AdminCaseResponse(
                item.getId(),
                item.getCategoryId(),
                item.getSceneId(),
                item.getTitle(),
                item.getSlug(),
                item.getClientName(),
                item.getLocation(),
                item.getSummary(),
                item.getBackground(),
                item.getCustomerNeed(),
                item.getSolution(),
                item.getImplementation(),
                item.getResultSummary(),
                item.getContentHtml(),
                item.getCoverMediaId(),
                Integer.valueOf(1).equals(item.getIsFeatured()),
                Integer.valueOf(1).equals(item.getHomePinned()),
                item.getSortOrder(),
                item.getStatus(),
                item.getSeoTitle(),
                item.getSeoDescription(),
                item.getSeoKeywords(),
                item.getPublishedAt(),
                item.getVersion(),
                products,
                scenes
        );
    }
}
