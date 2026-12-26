package com.codementor.review;

import com.codementor.model.ModelRequestConfig;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 小型内存 LRU 缓存；键对代码指纹、上下文与模型配置做定长 SHA-256 摘要，
 * 避免在缓存键中常驻数十 KB 的原始源码与画像字符串，同时保持严格隔离。
 */
public final class ReviewCache {

    private final int capacity;
    private final Map<String, CachedReview> entries;

    public record CachedReview(ReviewResult result, String learningReviewId) {
        public CachedReview {
            if (result == null) throw new IllegalArgumentException("result 不能为空");
            learningReviewId = learningReviewId == null ? "" : learningReviewId;
        }
    }

    public ReviewCache(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity 必须大于 0");
        }
        this.capacity = capacity;
        this.entries = new LinkedHashMap<>(capacity, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(
                    Map.Entry<String, CachedReview> eldest) {
                return size() > ReviewCache.this.capacity;
            }
        };
    }

    public synchronized Optional<CachedReview> get(
            ReviewContext context, ModelRequestConfig config) {
        return Optional.ofNullable(entries.get(key(context, config)));
    }

    public synchronized void put(
            ReviewContext context,
            ModelRequestConfig config,
            ReviewResult result,
            String learningReviewId) {
        entries.put(
                key(context, config),
                new CachedReview(result, learningReviewId));
    }

    void put(
            ReviewContext context,
            ModelRequestConfig config,
            ReviewResult result) {
        put(context, config, result, "");
    }

    public synchronized void clear() {
        entries.clear();
    }

    private static String key(
            ReviewContext context, ModelRequestConfig config) {
        MessageDigest digest = sha256();
        feed(digest, context.getFilePath());
        feed(digest, context.getTargetName());
        feed(digest, context.getTargetIdentity());
        feed(digest, context.getFingerprint());
        feed(digest, context.getReviewMode().name());
        feed(digest, context.getJavaWebContext().getRole().name());
        feed(digest, context.getJavaWebContext().getReviewFocus());
        feedList(digest, context.getJavaWebContext().getConcerns());
        feed(digest, context.getProjectRules());
        feed(digest, context.getProjectKnowledge());
        feed(digest, context.getSourceLanguage());
        feed(digest, context.getModelContext());
        feedList(digest, context.getTechnologyTags());
        feedList(digest, context.getDiagnostics());
        feed(digest, config.endpoint());
        feed(digest, config.model());
        feed(digest, config.teachingLevel().name());
        feed(digest, config.promptSchemaVersion());
        // Only when memory was attached, so keys without it stay exactly as before.
        if (!context.getLearnerMemoryDigest().isEmpty()) {
            feed(digest, "learner-memory");
            feed(digest, context.getLearnerMemoryDigest());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unreachable) {
            throw new IllegalStateException("SHA-256 unavailable", unreachable);
        }
    }

    private static void feedInt(MessageDigest digest, int value) {
        digest.update((byte) (value >>> 24));
        digest.update((byte) (value >>> 16));
        digest.update((byte) (value >>> 8));
        digest.update((byte) value);
    }

    private static void feed(MessageDigest digest, String value) {
        if (value == null) {
            feedInt(digest, -1);
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        feedInt(digest, bytes.length);
        digest.update(bytes);
    }

    private static void feedList(MessageDigest digest, List<String> values) {
        if (values == null) {
            feedInt(digest, -1);
            return;
        }
        feedInt(digest, values.size());
        for (String item : values) {
            feed(digest, item);
        }
    }
}
