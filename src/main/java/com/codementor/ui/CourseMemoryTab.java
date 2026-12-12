package com.codementor.ui;

import com.codementor.course.CourseData.CourseView;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.ButtonGroup;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;

/**
 * The 「记忆」 tab: 「讲义资料 | 提问记忆 | 我的卡点」, showing the course's handouts by default. The question
 * memory component is unchanged and still the only place that lists it; 「我的卡点」 is the learner's own memory
 * across courses and the code mentor.
 */
final class CourseMemoryTab extends JPanel {
    static final String HANDOUTS = "讲义资料";
    static final String QUESTIONS = "提问记忆";
    static final String LEARNER = "我的卡点";

    private final HandoutListView handouts;
    private final CourseMemoryPanel questions;
    private final LearnerMemoryView learner;
    private final CardLayout cards = new CardLayout();
    private final JPanel content = new JPanel(cards);
    private final JToggleButton handoutsButton = new JToggleButton(HANDOUTS, true);
    private final JToggleButton questionsButton = new JToggleButton(QUESTIONS);
    private final JToggleButton learnerButton = new JToggleButton(LEARNER);

    CourseMemoryTab(HandoutListView handouts, CourseMemoryPanel questions, LearnerMemoryView learner) {
        super(new BorderLayout(0, JBUI.scale(2)));
        this.handouts = handouts;
        this.questions = questions;
        this.learner = learner;
        ButtonGroup group = new ButtonGroup();
        group.add(handoutsButton);
        group.add(questionsButton);
        group.add(learnerButton);
        JPanel switcher = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        switcher.setBorder(JBUI.Borders.empty(2, 2, 0, 2));
        handoutsButton.getAccessibleContext().setAccessibleName(HANDOUTS);
        questionsButton.getAccessibleContext().setAccessibleName(QUESTIONS);
        learnerButton.getAccessibleContext().setAccessibleName(LEARNER);
        switcher.add(handoutsButton);
        switcher.add(questionsButton);
        switcher.add(learnerButton);
        add(switcher, BorderLayout.NORTH);
        content.add(handouts, HANDOUTS);
        content.add(questions, QUESTIONS);
        content.add(learner, LEARNER);
        add(content, BorderLayout.CENTER);
        handoutsButton.addActionListener(event -> cards.show(content, HANDOUTS));
        questionsButton.addActionListener(event -> cards.show(content, QUESTIONS));
        learnerButton.addActionListener(event -> showLearner());
        cards.show(content, HANDOUTS);
    }

    void showCourse(@Nullable CourseView course) {
        handouts.showCourse(course);
        questions.showCourse(course);
    }

    void showLearner() {
        learnerButton.setSelected(true);
        cards.show(content, LEARNER);
        learner.load();
    }

    void showHandouts() {
        handoutsButton.setSelected(true);
        cards.show(content, HANDOUTS);
    }

    void dispose() {
        handouts.dispose();
        questions.dispose();
        learner.dispose();
    }
}
