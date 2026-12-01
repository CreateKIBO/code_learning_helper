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

    public static boolean closed(Object host) {
        return ((CoursePlayerServiceTest.FakeHost) host).closed;
    }

    public static void restoreDefaultHost(CoursePlayerService service) {
        service.close();
        service.setHostFactoryForTests(null);
    }
}
