package com.phoneai.overlay;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class A11yGuardTest {
    @Test
    public void withoutUsKeepsOtherServicesInOrder() {
        String other1 = "com.a/com.a.Svc", other2 = "com.b/.B";
        assertEquals(other1 + ":" + other2, A11yGuard.withoutUs(other1 + ":" + A11yGuard.COMPONENT + ":" + other2));
        assertEquals(other1, A11yGuard.withoutUs(other1 + ":com.phoneai.overlay/.RippleAccessibilityService"));
    }

    @Test
    public void withoutUsHandlesEmpty() {
        assertEquals("", A11yGuard.withoutUs(null));
        assertEquals("", A11yGuard.withoutUs("null"));
        assertEquals("", A11yGuard.withoutUs(A11yGuard.COMPONENT));
        assertEquals("", A11yGuard.withoutUs(""));
    }
}
