package com.codementor.course.handout;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;

/** Ensures repeated Feishu link imports reuse one anonymous HttpClient instead of leaking selector threads. */
class FeishuFetcherReuseTest {
    @Test
    void defaultPolicySharesOneAnonymousHttpClient() {
        FeishuFetcher first = new FeishuFetcher();
        FeishuFetcher second = new FeishuFetcher();
        assertSame(first.clientForTests(), second.clientForTests());
    }
}
