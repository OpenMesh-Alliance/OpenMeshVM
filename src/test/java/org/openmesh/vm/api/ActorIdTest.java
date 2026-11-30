package org.openmesh.vm.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ActorIdTest {

    @Test
    void acceptsTheDocumentedCharacterClassesAndBoundaryLength() {
        assertEquals("aZ09-_.:", ActorId.of("aZ09-_." + ":").value());
        String boundary = "a".repeat(255);
        assertEquals(255, ActorId.of(boundary).value().length());
    }

    @Test
    void rejectsBlankTooLongAndDisallowedCharacters() {
        assertThrows(IllegalArgumentException.class, () -> ActorId.of(""));
        assertThrows(IllegalArgumentException.class, () -> ActorId.of("   "));
        assertThrows(IllegalArgumentException.class, () -> ActorId.of("a".repeat(256)));
        assertThrows(IllegalArgumentException.class, () -> ActorId.of("bad/id"));
        assertThrows(IllegalArgumentException.class, () -> ActorId.of("bad id"));
    }
}
