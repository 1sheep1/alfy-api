package com.alfy.api.service;

import com.alfy.api.common.ErrorCode;
import com.alfy.api.entity.Article;
import com.alfy.api.entity.ArticleMedia;
import com.alfy.api.entity.ApplicationScene;
import com.alfy.api.entity.CaseProject;
import com.alfy.api.entity.BaseFacility;
import com.alfy.api.entity.ContentPage;
import com.alfy.api.entity.MediaAsset;
import com.alfy.api.entity.Product;
import com.alfy.api.entity.HeroSlide;
import com.alfy.api.entity.HomeSection;
import com.alfy.api.entity.PageHero;
import com.alfy.api.entity.Partner;
import com.alfy.api.entity.ProductCategory;
import com.alfy.api.entity.SeoGlobalSetting;
import com.alfy.api.entity.SeoRouteSetting;
import com.alfy.api.entity.SiteSetting;
import com.alfy.api.entity.TechnologyPage;
import com.alfy.api.entity.TeamMember;
import com.alfy.api.exception.BusinessException;
import com.alfy.api.mapper.ArticleMapper;
import com.alfy.api.mapper.ArticleMediaMapper;
import com.alfy.api.mapper.ApplicationSceneMapper;
import com.alfy.api.mapper.BaseFacilityMapper;
import com.alfy.api.mapper.CaseProjectMapper;
import com.alfy.api.mapper.ContentPageMapper;
import com.alfy.api.mapper.HomeSectionMapper;
import com.alfy.api.mapper.MediaAssetMapper;
import com.alfy.api.mapper.PartnerMapper;
import com.alfy.api.mapper.ProductCategoryMapper;
import com.alfy.api.mapper.ProductMapper;
import com.alfy.api.mapper.HeroSlideMapper;
import com.alfy.api.mapper.PageHeroMapper;
import com.alfy.api.mapper.SeoGlobalSettingMapper;
import com.alfy.api.mapper.SeoRouteSettingMapper;
import com.alfy.api.mapper.SiteSettingMapper;
import com.alfy.api.mapper.TeamMemberMapper;
import com.alfy.api.mapper.TechnologyPageMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Set;
import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 统一控制公开媒体：只有被已发布内容引用的文件才可读取。
 *
 * <p>对公开校验结果增加短 TTL 本地缓存，避免首页并发加载十余张图片时每张都触发十余次查库与大字段扫描。</p>
 */
@Service
@RequiredArgsConstructor
public class PublicMediaService {

    private static final String PUBLISHED = "PUBLISHED";
    private static final long POSITIVE_CACHE_TTL_MILLIS = 60_000L;
    private static final long NEGATIVE_CACHE_TTL_MILLIS = 10_000L;
    private static final int MAX_CACHE_ENTRIES = 5_000;

    private final MediaAssetMapper mediaAssetMapper;
    private final ArticleMediaMapper articleMediaMapper;
    private final ArticleMapper articleMapper;
    private final ProductMapper productMapper;
    private final ProductCategoryMapper productCategoryMapper;
    private final ApplicationSceneMapper applicationSceneMapper;
    private final CaseProjectMapper caseProjectMapper;
    private final HeroSlideMapper heroSlideMapper;
    private final HomeSectionMapper homeSectionMapper;
    private final PageHeroMapper pageHeroMapper;
    private final PartnerMapper partnerMapper;
    private final SiteSettingMapper siteSettingMapper;
    private final SeoGlobalSettingMapper seoGlobalSettingMapper;
    private final SeoRouteSettingMapper seoRouteSettingMapper;
    private final TechnologyPageMapper technologyPageMapper;
    private final ContentPageMapper contentPageMapper;
    private final TeamMemberMapper teamMemberMapper;
    private final BaseFacilityMapper baseFacilityMapper;

    private final ConcurrentHashMap<Long, CachedMedia> publicMediaCache = new ConcurrentHashMap<>();

    public MediaAsset getPublicMedia(Long mediaId) {
        long now = System.currentTimeMillis();
        CachedMedia cached = publicMediaCache.get(mediaId);
        if (cached != null && cached.expiresAt() > now) {
            if (cached.media() == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "媒体资源不存在或尚未公开");
            }
            return cached.media();
        }

        MediaAsset media = mediaAssetMapper.selectById(mediaId);
        boolean accessible = media != null && isPubliclyReferenced(mediaId);
        if (publicMediaCache.size() >= MAX_CACHE_ENTRIES) {
            publicMediaCache.clear();
        }
        publicMediaCache.put(
                mediaId,
                new CachedMedia(
                        accessible ? media : null,
                        now + (accessible ? POSITIVE_CACHE_TTL_MILLIS : NEGATIVE_CACHE_TTL_MILLIS)
                )
        );
        if (!accessible) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "媒体资源不存在或尚未公开");
        }
        return media;
    }

    public void evict(Long mediaId) {
        if (mediaId != null) {
            publicMediaCache.remove(mediaId);
        }
    }

    public void evictAll() {
        publicMediaCache.clear();
    }

    private boolean isPubliclyReferenced(Long mediaId) {
        return belongsToPublishedHeroSlide(mediaId)
                || belongsToHomeSection(mediaId)
                || belongsToPublishedScene(mediaId)
                || belongsToPublishedCase(mediaId)
                || belongsToPublishedArticle(mediaId)
                || belongsToPublishedProduct(mediaId)
                || belongsToProductCategory(mediaId)
                || belongsToPublishedPageHero(mediaId)
                || belongsToPublishedPartner(mediaId)
                || belongsToPublishedTechnologyPage(mediaId)
                || belongsToPublishedContentPage(mediaId)
                || belongsToSiteSetting(mediaId)
                || belongsToSeoSetting(mediaId)
                || belongsToAboutPage(mediaId);
    }

    private boolean belongsToPublishedArticle(Long mediaId) {
        if (articleMapper.selectCount(new LambdaQueryWrapper<Article>()
                .eq(Article::getCoverMediaId, mediaId)
                .eq(Article::getStatus, PUBLISHED)) > 0) {
            return true;
        }
        Set<Long> articleIds = articleMediaMapper.selectList(new LambdaQueryWrapper<ArticleMedia>()
                        .eq(ArticleMedia::getMediaId, mediaId))
                .stream().map(ArticleMedia::getArticleId).collect(Collectors.toSet());
        return !articleIds.isEmpty() && articleMapper.selectCount(new LambdaQueryWrapper<Article>()
                .in(Article::getId, articleIds).eq(Article::getStatus, PUBLISHED)) > 0;
    }

    private boolean belongsToPublishedProduct(Long mediaId) {
        return productMapper.selectCount(new LambdaQueryWrapper<Product>()
                .eq(Product::getCoverMediaId, mediaId)
                .eq(Product::getStatus, PUBLISHED)) > 0;
    }

    private boolean belongsToPublishedScene(Long mediaId) {
        return applicationSceneMapper.selectCount(new LambdaQueryWrapper<ApplicationScene>()
                .eq(ApplicationScene::getCoverMediaId, mediaId)
                .eq(ApplicationScene::getStatus, PUBLISHED)) > 0;
    }

    private boolean belongsToPublishedCase(Long mediaId) {
        if (caseProjectMapper.selectCount(new LambdaQueryWrapper<CaseProject>()
                .eq(CaseProject::getCoverMediaId, mediaId)
                .eq(CaseProject::getStatus, PUBLISHED)) > 0) {
            return true;
        }
        // 已发布案例正文以 alfy-media:<id> 占位符引用图片，需要一并识别。后跟 " 或 '
        // 用于精确匹配 ID 边界，避免 alfy-media:1234 误判为 alfy-media:12。
        String reference = "alfy-media:" + mediaId;
        return caseProjectMapper.selectCount(new LambdaQueryWrapper<CaseProject>()
                .eq(CaseProject::getStatus, PUBLISHED)
                .and(q -> q.like(CaseProject::getContentHtml, reference + "\"")
                        .or().like(CaseProject::getContentHtml, reference + "'"))) > 0;
    }

    private boolean belongsToPublishedHeroSlide(Long mediaId) {
        LocalDateTime now = LocalDateTime.now();
        return heroSlideMapper.selectCount(new LambdaQueryWrapper<HeroSlide>()
                .and(q -> q.eq(HeroSlide::getDesktopMediaId, mediaId).or().eq(HeroSlide::getMobileMediaId, mediaId))
                .eq(HeroSlide::getStatus, PUBLISHED)
                .and(q -> q.isNull(HeroSlide::getStartsAt).or().le(HeroSlide::getStartsAt, now))
                .and(q -> q.isNull(HeroSlide::getEndsAt).or().gt(HeroSlide::getEndsAt, now))) > 0;
    }

    private boolean belongsToPublishedPageHero(Long mediaId) {
        return pageHeroMapper.selectCount(new LambdaQueryWrapper<PageHero>()
                .and(q -> q.eq(PageHero::getBackgroundMediaId, mediaId).or().eq(PageHero::getMobileBackgroundMediaId, mediaId))
                .eq(PageHero::getStatus, PUBLISHED)) > 0;
    }

    private boolean belongsToPublishedTechnologyPage(Long mediaId) {
        if (technologyPageMapper.selectCount(new LambdaQueryWrapper<TechnologyPage>()
                .eq(TechnologyPage::getHeroMediaId, mediaId)
                .eq(TechnologyPage::getStatus, PUBLISHED)) > 0) {
            return true;
        }
        String reference = "alfy-media:" + mediaId;
        String jsonMediaId = "\"imageMediaId\"[[:space:]]*:[[:space:]]*"
                + mediaId + "([^0-9]|$)";
        return technologyPageMapper.selectCount(new LambdaQueryWrapper<TechnologyPage>()
                .eq(TechnologyPage::getStatus, PUBLISHED)
                .and(q -> q.like(TechnologyPage::getContentHtml, reference + "\"")
                        .or().like(TechnologyPage::getContentHtml, reference + "'")
                        .or().apply("capability_rows_json REGEXP {0}", jsonMediaId))) > 0;
    }

    private boolean belongsToHomeSection(Long mediaId) {
        return homeSectionMapper.selectCount(new LambdaQueryWrapper<HomeSection>()
                .eq(HomeSection::getEnabled, 1)
                .and(q -> q.eq(HomeSection::getImageMediaId, mediaId)
                        .or().eq(HomeSection::getMobileMediaId, mediaId))) > 0;
    }

    private boolean belongsToProductCategory(Long mediaId) {
        return productCategoryMapper.selectCount(new LambdaQueryWrapper<ProductCategory>()
                .eq(ProductCategory::getCoverMediaId, mediaId)
                .eq(ProductCategory::getStatus, 1)) > 0;
    }

    private boolean belongsToPublishedPartner(Long mediaId) {
        return partnerMapper.selectCount(new LambdaQueryWrapper<Partner>()
                .eq(Partner::getLogoMediaId, mediaId)
                .eq(Partner::getStatus, PUBLISHED)) > 0;
    }

    private boolean belongsToSeoSetting(Long mediaId) {
        return seoGlobalSettingMapper.selectCount(new LambdaQueryWrapper<SeoGlobalSetting>()
                        .eq(SeoGlobalSetting::getDefaultOgMediaId, mediaId)) > 0
                || seoRouteSettingMapper.selectCount(new LambdaQueryWrapper<SeoRouteSetting>()
                        .eq(SeoRouteSetting::getOgMediaId, mediaId)) > 0;
    }

    private boolean belongsToPublishedContentPage(Long mediaId) {
        if (contentPageMapper.selectCount(new LambdaQueryWrapper<ContentPage>()
                .eq(ContentPage::getCoverMediaId, mediaId)
                .eq(ContentPage::getStatus, PUBLISHED)) > 0) {
            return true;
        }
        // 单页的结构化内容（例如“关于我们”的发展历程）同样可以引用素材库。
        // 仅匹配完整数字 ID，避免 imageMediaId: 6460 误将素材 646 暴露为公开资源。
        String jsonMediaId = "\"imageMediaId\"[[:space:]]*:[[:space:]]*"
                + mediaId + "([^0-9]|$)";
        return contentPageMapper.selectCount(new LambdaQueryWrapper<ContentPage>()
                .eq(ContentPage::getStatus, PUBLISHED)
                .and(query -> query.apply("content_json REGEXP {0}", jsonMediaId))) > 0;
    }

    private boolean belongsToSiteSetting(Long mediaId) {
        return siteSettingMapper.selectCount(new LambdaQueryWrapper<SiteSetting>()
                .and(q -> q.eq(SiteSetting::getLogoMediaId, mediaId).or().eq(SiteSetting::getWechatQrMediaId, mediaId))) > 0;
    }

    /** 关于我们页面的团队成员头像与产业布局图片，启用即公开。 */
    private boolean belongsToAboutPage(Long mediaId) {
        return teamMemberMapper.selectCount(new LambdaQueryWrapper<TeamMember>()
                        .eq(TeamMember::getPhotoMediaId, mediaId)
                        .eq(TeamMember::getEnabled, 1)) > 0
                || baseFacilityMapper.selectCount(new LambdaQueryWrapper<BaseFacility>()
                        .eq(BaseFacility::getImageMediaId, mediaId)
                        .eq(BaseFacility::getEnabled, 1)) > 0;
    }

    private record CachedMedia(MediaAsset media, long expiresAt) { }
}
