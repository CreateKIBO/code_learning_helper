package com.codementor.action;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MentorTargetsTest {
    @Test
    void acceptsMultilangFilesAndGatesJavaOnTheJavaPlugin() {
        assertTrue(MentorTargets.accepted("cart.py", false));
        assertTrue(MentorTargets.accepted("cart.pyw", false));
        assertTrue(MentorTargets.accepted("repo.go", false));
        assertTrue(MentorTargets.accepted("add.c", false));
        assertTrue(MentorTargets.accepted("add.h", false));
        assertTrue(MentorTargets.accepted("cart.cc", false));
        assertTrue(MentorTargets.accepted("cart.cpp", false));
        assertTrue(MentorTargets.accepted("cart.cxx", false));
        assertTrue(MentorTargets.accepted("cart.hpp", false));
        assertTrue(MentorTargets.accepted("cart.hh", false));
        assertTrue(MentorTargets.accepted("cart.hxx", false));
        assertFalse(MentorTargets.accepted("Demo.java", false));
        assertTrue(MentorTargets.accepted("Demo.java", true));
        assertFalse(MentorTargets.accepted("notes.txt", true));
        assertFalse(MentorTargets.accepted(null, true));
    }
}
