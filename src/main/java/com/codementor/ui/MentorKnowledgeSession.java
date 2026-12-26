package com.codementor.ui;

/** Java-only project profile controls. The mentor panel holds this only when the Java plugin is present. */
interface MentorKnowledgeSession {
    String statusText();

    void openManager();

    void dispose();
}
