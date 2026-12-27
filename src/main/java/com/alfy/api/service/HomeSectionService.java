package com.alfy.api.service;

import com.alfy.api.common.ErrorCode;
import com.alfy.api.dto.HomeSectionResponse;
import com.alfy.api.dto.HomeSectionUpsertRequest;
import com.alfy.api.entity.HomeSection;
import com.alfy.api.exception.BusinessException;
import com.alfy.api.mapper.HomeSectionMapper;
import com.alfy.api.security.AdminPrincipal;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class HomeSectionService {

    private static final Pattern KEY = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");

    private final HomeSectionMapper mapper;
    private final AdminOperationLogService logs;

    public List<HomeSectionResponse> list(boolean publicOnly) {
        return mapper.selectList(new LambdaQueryWrapper<HomeSection>()
                        .eq(publicOnly, HomeSection::getEnabled, 1)
                        .orderByAsc(HomeSection::getSortOrder)
                        .orderByAsc(HomeSection::getId))
                .stream()
                .map(this::toResponse)
                .toList();
    }

    public HomeSectionResponse get(Long id) {
        return toResponse(require(id));
    }

    @Transactional
    public HomeSectionResponse create(HomeSectionUpsertRequest request, AdminPrincipal principal) {
        validate(request, null);
        HomeSection section = new HomeSection();
        apply(section, request);
        mapper.insert(section);
        logs.record(principal.id(), "CREATE", "HOME_SECTION", section.getId(), "创建首页区块 " + section.getSectionKey());
        return get(section.getId());
    }

    @Transactional
    public HomeSectionResponse update(Long id, HomeSectionUpsertRequest request, AdminPrincipal principal) {
        HomeSection section = require(id);
        if (request.version() == null || !request.version().equals(section.getVersion())) {
            throw new BusinessException(ErrorCode.CONFLICT, "首页区块已被其他管理员修改，请刷新后重试");
        }
        validate(request, id);
        apply(section, request);
        if (mapper.updateById(section) != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "首页区块已被其他管理员修改");
        }
        logs.record(principal.id(), "UPDATE", "HOME_SECTION", id, "更新首页区块 " + section.getSectionKey());
        return get(id);
    }

    @Transactional
    public void delete(Long id, AdminPrincipal principal) {
        HomeSection section = require(id);
        mapper.deleteById(id);
        logs.record(principal.id(), "DELETE", "HOME_SECTION", id, "删除首页区块 " + section.getSectionKey());
    }

    private void validate(HomeSectionUpsertRequest request, Long currentId) {
        String key = request.sectionKey().trim();
        if (!KEY.matcher(key).matches()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "sectionKey 仅支持小写字母、数字和连字符");
        }
        HomeSection other = mapper.selectOne(new LambdaQueryWrapper<HomeSection>()
                .eq(HomeSection::getSectionKey, key));
        if (other != null && !other.getId().equals(currentId)) {
            throw new BusinessException(ErrorCode.CONFLICT, "首页区块标识已存在");
        }
    }

    private void apply(HomeSection section, HomeSectionUpsertRequest request) {
        section.setSectionKey(request.sectionKey().trim());
        section.setLabel(request.label().trim());
        section.setEyebrow(trim(request.eyebrow()));
        section.setTitle(request.title().trim());
        section.setHighlightText(trim(request.highlightText()));
        section.setDescriptionText(trim(request.description()));
        section.setImageMediaId(request.imageMediaId());
        section.setMobileMediaId(request.mobileMediaId());
        section.setButtonLabel(trim(request.buttonLabel()));
        section.setButtonTarget(trim(request.buttonTarget()));
        section.setEnabled(request.enabled() == null || Boolean.TRUE.equals(request.enabled()) ? 1 : 0);
        section.setSortOrder(request.sortOrder() == null ? 0 : request.sortOrder());
    }

    private HomeSection require(Long id) {
        HomeSection section = mapper.selectById(id);
        if (section == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "首页区块不存在");
        }
        return section;
    }

    private HomeSectionResponse toResponse(HomeSection section) {
        return new HomeSectionResponse(
                section.getId(),
                section.getSectionKey(),
                section.getLabel(),
                section.getEyebrow(),
                section.getTitle(),
                section.getHighlightText(),
                section.getDescriptionText(),
                section.getImageMediaId(),
                url(section.getImageMediaId()),
                section.getMobileMediaId(),
                url(section.getMobileMediaId()),
                section.getButtonLabel(),
                section.getButtonTarget(),
                Integer.valueOf(1).equals(section.getEnabled()),
                section.getSortOrder(),
                section.getVersion(),
                section.getUpdatedAt()
        );
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }

    private static String url(Long id) {
        return id == null ? null : "/api/v1/public/media/" + id;
    }
}
