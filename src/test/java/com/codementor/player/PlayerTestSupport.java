package com.codementor.player;

import java.util.List;

/** Lets tests in other packages replace the native host of the application player. */
public final class PlayerTestSupport {
    private PlayerTestSupport() {}

    /** Returns an opaque handle for {@link #openedLessons} and {@link #closed}. */
    public static Object installFakeHost(CoursePlayerService service) {
        CoursePlayerServiceTest.FakeHost host = new CoursePlayerServiceTest.FakeHost();
        service.close();
        service.setHostFactoryForTests(failed -> host);
        return host;
    }

    public static List<String> openedLessons(Object host) {
        return ((CoursePlayerServiceTest.FakeHost) host).requests.stream()
                .map(request -> request.lessonId() + "@" + request.seconds() + (request.seekInPlace() ? ":seek" : ":load"))
                .toList();
    }

    public static List<Integer> seeks(Object host) {
        return ((CoursePlayerServiceTest.FakeHost) host).seeks;
    }

    public static long lastGeneration(Object host) {
        var requests = ((CoursePlayerServiceTest.FakeHost) host).requests;
        return requests.get(requests.size() - 1).generation();
    }

    public static boolean closed(Object host) {
        return ((CoursePlayerServiceTest.FakeHost) host).closed;
    }

    /** Runs local-file preparation inline and uses {@code server} instead of the application media server. */
    public static void useInlineLocalMedia(CoursePlayerService service, LocalMediaServer server) {
        service.setBackgroundExecutorForTests(Runnable::run);
        service.setMediaServerForTests(server);
    }

    public static void restoreDefaultHost(CoursePlayerService service) {
        service.close();
        service.setHostFactoryForTests(null);
        service.setBackgroundExecutorForTests(com.intellij.util.concurrency.AppExecutorUtil.getAppExecutorService());
        service.setMediaServerForTests(null);
    }
}
