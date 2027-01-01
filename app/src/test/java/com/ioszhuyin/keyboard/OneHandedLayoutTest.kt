package com.ioszhuyin.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OneHandedLayoutTest {
    @Test
    fun offKeepsTheFullWidthAndNoStrip() {
        assertEquals(0f to 400f, OneHandedLayout.keyArea(400f, OneHandedLayout.OFF, 80f))
        assertNull(OneHandedLayout.stripArea(400f, OneHandedLayout.OFF, 80f))
    }

    @Test
    fun sidesShrinkKeysTowardThatEdgeAndPutTheStripOpposite() {
        // 18% of 400 = 72, under the 80 cap.
        assertEquals(0f to 328f, OneHandedLayout.keyArea(400f, OneHandedLayout.LEFT, 80f))
        assertEquals(328f to 400f, OneHandedLayout.stripArea(400f, OneHandedLayout.LEFT, 80f))
        assertEquals(72f to 400f, OneHandedLayout.keyArea(400f, OneHandedLayout.RIGHT, 80f))
        assertEquals(0f to 72f, OneHandedLayout.stripArea(400f, OneHandedLayout.RIGHT, 80f))
    }

    @Test
    fun wideScreensCapTheStrip() {
        assertEquals(0f to 920f, OneHandedLayout.keyArea(1000f, OneHandedLayout.LEFT, 80f))
    }

    @Test
    fun unknownValuesMeanOffAndMoveFlipsSides() {
        assertEquals(OneHandedLayout.OFF, OneHandedLayout.normalize("middle"))
        assertEquals(OneHandedLayout.OFF, OneHandedLayout.normalize(null))
        assertEquals(OneHandedLayout.RIGHT, OneHandedLayout.otherSide(OneHandedLayout.LEFT))
        assertEquals(OneHandedLayout.LEFT, OneHandedLayout.otherSide(OneHandedLayout.RIGHT))
    }
}

class OneHandedSwipeTest {
    @org.junit.Test fun swipesStepAlongLeftFullRightAndStopAtTheEnds() {
        val go = OneHandedLayout::afterSwipe
        org.junit.Assert.assertEquals(OneHandedLayout.RIGHT, go(OneHandedLayout.OFF, 1))
        org.junit.Assert.assertEquals(OneHandedLayout.LEFT, go(OneHandedLayout.OFF, -1))
        org.junit.Assert.assertEquals(OneHandedLayout.OFF, go(OneHandedLayout.RIGHT, -1))
        org.junit.Assert.assertEquals(OneHandedLayout.RIGHT, go(OneHandedLayout.RIGHT, 1))
    }
}
