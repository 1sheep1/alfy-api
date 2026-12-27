package com.alfy.api.service;

import com.alfy.api.dto.NotFoundLogResponse;
import com.alfy.api.dto.NotFoundReportRequest;
import com.alfy.api.entity.NotFoundLog;
import com.alfy.api.mapper.NotFoundLogMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class NotFoundLogService {

    private static final int MAX_LIST_RESULTS = 200;

    private final NotFoundLogMapper notFoundLogMapper;

    @Transactional
    public void record(NotFoundReportRequest request) {
        String path = request.path().trim();
        String referer = trim(request.referer());
        int updated = notFoundLogMapper.update(null, new LambdaUpdateWrapper<NotFoundLog>()
                .eq(NotFoundLog::getPath, path)
                .setSql("hit_count = COALESCE(hit_count, 0) + 1")
                .set(NotFoundLog::getLastReferer, referer)
                .set(NotFoundLog::getLastSeenAt, LocalDateTime.now()));
        if (updated > 0) {
            return;
        }
        NotFoundLog log = new NotFoundLog();
        log.setPath(path);
        log.setLastReferer(referer);
        log.setHitCount(1L);
        try {
            notFoundLogMapper.insert(log);
        } catch (DuplicateKeyException ignored) {
            notFoundLogMapper.update(null, new LambdaUpdateWrapper<NotFoundLog>()
                    .eq(NotFoundLog::getPath, path)
                    .setSql("hit_count = COALESCE(hit_count, 0) + 1")
                    .set(NotFoundLog::getLastReferer, referer)
                    .set(NotFoundLog::getLastSeenAt, LocalDateTime.now()));
        }
    }

    public List<NotFoundLogResponse> list() {
        return notFoundLogMapper.selectList(new LambdaQueryWrapper<NotFoundLog>()
                        .orderByDesc(NotFoundLog::getHitCount)
                        .orderByDesc(NotFoundLog::getLastSeenAt)
                        .last("LIMIT " + MAX_LIST_RESULTS))
                .stream()
                .map(item -> new NotFoundLogResponse(
                        item.getId(),
                        item.getPath(),
                        item.getLastReferer(),
                        item.getHitCount() == null ? 0 : item.getHitCount(),
                        item.getFirstSeenAt(),
                        item.getLastSeenAt()
                ))
                .toList();
    }

    private String trim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
