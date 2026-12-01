package com.codementor.ui;

import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.jcef.JBCefApp;
import com.intellij.ui.jcef.JBCefBrowser;
import com.intellij.util.ui.JBUI;

import javax.swing.JButton;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.net.URI;

/** Owns one embedded player while the lesson is visible. All calls are made on the EDT. */
final class CourseVideoPanel extends JPanel {
    private static final Logger LOG = Logger.getInstance(CourseVideoPanel.class);
    private final JButton coursePage = new JButton("课程原页");
    private final JPanel screen = new JPanel(new BorderLayout());
    private JBCefBrowser browser;
    private WindowsVideoCanvas windowsPlayer;
    private URI watchUrl;

    CourseVideoPanel(Runnable close) {
        super(new BorderLayout());
        setMinimumSize(JBUI.size(0, 60));
        JPanel actions = new JPanel(new WrapLayout(FlowLayout.LEFT, 4, 0));
        JButton external = new JButton("在浏览器打开");
        external.addActionListener(event -> {
            URI target = watchUrl;
            if (target != null) {
                BrowserUtil.browse(target);
                close.run();
            }
        });
        JButton collapse = new JButton("收起视频");
        collapse.addActionListener(event -> close.run());
        coursePage.setToolTipText("外链限制播放时，在这个窗口打开本集的 B 站课程页");
        coursePage.setVisible(false);
        coursePage.addActionListener(event -> {
            if (windowsPlayer != null && watchUrl != null) windowsPlayer.load(watchUrl);
        });
        actions.add(coursePage);
        actions.add(external);
        actions.add(collapse);
        add(actions, BorderLayout.NORTH);
        add(screen, BorderLayout.CENTER);
    }

    void open(URI embed, URI external) {
        watchUrl = external;
        try {
            if (!GraphicsEnvironment.isHeadless() && SystemInfo.isWindows
                    && "amd64".equalsIgnoreCase(System.getProperty("os.arch"))) {
                coursePage.setVisible(true);
                if (windowsPlayer == null) {
                    windowsPlayer = new WindowsVideoCanvas(embed, this::initializationFailed,
                            () -> ApplicationManager.getApplication().getService(WindowsVideoRuntime.class));
                    screen.removeAll();
                    screen.add(windowsPlayer, BorderLayout.CENTER);
                    screen.revalidate();
                } else {
                    windowsPlayer.load(embed);
                }
                return;
            }
            if (browser == null) {
                if (GraphicsEnvironment.isHeadless() || !JBCefApp.isSupported()) {
                    unavailable();
                    return;
                }
                browser = new JBCefBrowser();
                screen.removeAll();
                screen.add(browser.getComponent(), BorderLayout.CENTER);
            }
            browser.loadHTML(playerDocument(embed));
        } catch (RuntimeException | LinkageError error) {
            initializationFailed(error);
        }
    }

    private void initializationFailed(Throwable error) {
        LOG.warn("Unable to initialize the course video player", error);
        releaseBrowser();
        unavailable();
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

    private void unavailable() {
        screen.removeAll();
        screen.add(new JBLabel("视频组件未能启动，请点「在浏览器打开」。"), BorderLayout.CENTER);
        screen.revalidate();
        screen.repaint();
    }

    void stop() {
        watchUrl = null;
        releaseBrowser();
    }

    private void releaseBrowser() {
        coursePage.setVisible(false);
        if (windowsPlayer != null) {
            windowsPlayer.stop();
            windowsPlayer = null;
        }
        screen.removeAll();
        if (browser != null) {
            Disposer.dispose(browser);
            browser = null;
        }
    }
}
