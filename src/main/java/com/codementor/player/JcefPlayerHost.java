package com.codementor.player;

import com.codementor.course.LessonContent;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.jcef.JBCefApp;
import com.intellij.ui.jcef.JBCefBrowser;
import com.intellij.util.ui.JBUI;

import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.URI;

/**
 * Fallback for platforms without the Windows player, or when WebView2 cannot start: an IDE-wide
 * top-level window with JCEF showing Bilibili's embeddable player. Media shortcuts and floating notes
 * are not available here; notes stay in the tool window. EDT only.
 */
final class JcefPlayerHost implements CoursePlayerHost {
    private final Callbacks callbacks;
    private JFrame frame;
    private JBCefBrowser browser;
    private final JBLabel title = new JBLabel();
    private final JButton previous = new JButton("上一集");
    private final JButton next = new JButton("下一集");
    private URI watchUrl;

    JcefPlayerHost(Callbacks callbacks) {
        this.callbacks = callbacks;
        previous.addActionListener(event -> callbacks.navigate(-1));
        next.addActionListener(event -> callbacks.navigate(1));
    }

    static boolean isSupported() {
        try {
            return !GraphicsEnvironment.isHeadless() && JBCefApp.isSupported();
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    @Override public String name() { return "IDEA 内置浏览器"; }

    @Override public boolean supportsMediaControl() { return false; }

    @Override public boolean supportsNotes() { return false; }

    @Override
    public void open(OpenRequest request) {
        watchUrl = request.watchUrl();
        title.setText(request.lessonTitle());
        previous.setEnabled(request.hasPrevious());
        next.setEnabled(request.hasNext());
        if (request.seekInPlace() && browser != null) return;
        try {
            if (frame == null) create();
            if (request.local()) browser.loadURL(request.watchUrl().toASCIIString());
            else browser.loadHTML(playerDocument(request.embedUrl()));
            frame.setTitle("CodeMentor 课程播放器 - " + request.lessonTitle());
            if (!frame.isVisible()) frame.setVisible(true);
        } catch (RuntimeException | LinkageError error) {
            callbacks.failed(this, error);
        }
    }

    private void create() {
        browser = new JBCefBrowser();
        frame = new JFrame("CodeMentor 课程播放器");
        frame.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) { close(); }
        });
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        JButton external = new JButton("在浏览器打开");
        external.addActionListener(event -> callbacks.openInBrowser());
        actions.add(previous);
        actions.add(next);
        actions.add(external);
        JPanel top = new JPanel(new BorderLayout());
        title.setBorder(JBUI.Borders.empty(0, 8));
        top.add(title, BorderLayout.CENTER);
        top.add(actions, BorderLayout.EAST);
        frame.getContentPane().add(top, BorderLayout.NORTH);
        frame.getContentPane().add(browser.getComponent(), BorderLayout.CENTER);
        frame.setSize(JBUI.scale(680), JBUI.scale(440));
        frame.setLocationByPlatform(true);
    }

    static String playerDocument(URI embed) {
        // The remote frame can play media but cannot navigate its host or open popups.
        return """
                <!doctype html><html><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <style>html,body,iframe{margin:0;border:0;width:100%%;height:100%%;display:block;background:#171717}</style>
                </head><body><iframe title="课程视频" src="%s"
                sandbox="allow-scripts allow-same-origin allow-presentation"
                allow="autoplay; fullscreen" allowfullscreen></iframe></body></html>
                """.formatted(embed.toASCIIString().replace("&", "&amp;"));
    }

    @Override public void command(Command command) {}

    @Override public void seekTo(int seconds) {}

    @Override
    public void toggleVisible() {
        if (frame != null) frame.setVisible(!frame.isVisible());
    }

    @Override public void toggleNotes() {}

    @Override public void ideActivation(boolean active) {}

    @Override public void showLessonContent(LessonContent.Snapshot snapshot) {}

    @Override public void notesSaved(String courseId, String lessonId, long editRevision, String failure) {}

    @Override public void insertIntoNotes(String courseId, String lessonId, String text) {}

    @Override public void notesMessage(String courseId, String lessonId, String message) {}

    @Override public void flushNotes(long token) { callbacks.notesFlushed(token); }

    @Override
    public void close() {
        JFrame closing = frame;
        frame = null;
        if (browser != null) Disposer.dispose(browser);
        browser = null;
        if (closing != null) closing.dispose();
        callbacks.closed(this);
    }

    URI watchUrl() { return watchUrl; }
}
