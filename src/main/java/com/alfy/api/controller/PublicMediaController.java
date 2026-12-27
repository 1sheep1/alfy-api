package com.alfy.api.controller;

import com.alfy.api.common.ErrorCode;
import com.alfy.api.entity.MediaAsset;
import com.alfy.api.exception.BusinessException;
import com.alfy.api.service.MediaThumbnailService;
import com.alfy.api.service.PublicMediaService;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.WebRequest;

import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

/** 只输出已发布文章、产品等公开内容所关联的媒体文件，支持按需尺寸变体与 ETag 304 协商缓存。 */
@RestController
@RequestMapping("/api/v1/public/media")
@RequiredArgsConstructor
public class PublicMediaController {

    private final PublicMediaService publicMediaService;
    private final MediaThumbnailService mediaThumbnailService;

    @GetMapping("/{mediaId}")
    public ResponseEntity<Resource> getMedia(
            @PathVariable @Min(1) Long mediaId,
            @RequestParam(name = "w", required = false) Integer width,
            WebRequest webRequest
    ) {
        MediaAsset media = publicMediaService.getPublicMedia(mediaId);
        MediaThumbnailService.ThumbnailResource variant;
        try {
            variant = mediaThumbnailService.getPublicVariant(media, width);
        } catch (IOException exception) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "媒体文件不存在");
        }
        if (webRequest.checkNotModified(variant.etag())) {
            return null;
        }
        long length;
        try {
            length = Files.size(variant.path());
        } catch (IOException exception) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "媒体文件不存在");
        }
        MediaType contentType = MediaType.parseMediaType(variant.mimeType());
        return ResponseEntity.ok()
                .contentType(contentType)
                .contentLength(length)
                .eTag(variant.etag())
                .cacheControl(CacheControl.maxAge(30, TimeUnit.DAYS).cachePublic())
                .body(new FileSystemResource(variant.path()));
    }
}
