package com.mirai.whiteboard.ai;

import com.mirai.whiteboard.exception.BizException;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 简单的按用户滑动窗口限流（每分钟 30 次 AI 调用）。
 */
@Component
public class AiRateLimiter {

    private static final int MAX_PER_MINUTE = 30;
    private static final long WINDOW_MILLIS = 60_000L;

    private final ConcurrentHashMap<Long, Deque<Long>> windows = new ConcurrentHashMap<>();

    public void check(Long userId) {
        if (userId == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Deque<Long> window = windows.computeIfAbsent(userId, k -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && now - window.peekFirst() > WINDOW_MILLIS) {
                window.pollFirst();
            }
            if (window.size() >= MAX_PER_MINUTE) {
                throw BizException.tooManyRequests("AI 调用过于频繁，请稍后再试");
            }
            window.addLast(now);
        }
    }
}
