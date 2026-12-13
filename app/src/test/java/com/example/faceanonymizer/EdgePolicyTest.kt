package com.example.faceanonymizer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgePolicyTest {
    @Test
    fun touchesEdge() {
        assertTrue(EdgePolicy.touchesEdge(FloatRect(0f, 0.3f, 0.1f, 0.5f)))
        assertTrue(EdgePolicy.touchesEdge(FloatRect(0.8f, 0.3f, 0.995f, 0.5f)))
        assertTrue(!EdgePolicy.touchesEdge(FloatRect(0.3f, 0.3f, 0.5f, 0.5f)))
    }

    @Test
    fun extendsOnlyTowardNearBorders() {
        val ext = EdgePolicy.extendToBorder(FloatRect(20f, 300f, 200f, 500f), 1000f, 1000f)!!
        assertEquals(FloatRect(0f, 300f, 200f, 500f), ext)
        val corner = EdgePolicy.extendToBorder(FloatRect(950f, 960f, 990f, 995f), 1000f, 1000f)!!
        assertEquals(FloatRect(950f, 960f, 1000f, 1000f), corner)
        assertNull(EdgePolicy.extendToBorder(FloatRect(300f, 300f, 500f, 500f), 1000f, 1000f))
    }

    @Test
    fun gateLetsCutFaceAtEdgeThroughImmediately() {
        val gate = SecondaryFaceGate(minScore = 0.35f)
        // Useknutá tvář u levého okraje: úzká (poměr ~0,35) a skóre 0,65 – dřív by čekala na potvrzení a neprošla tvarem.
        val cut = DetectorFace(FloatRect(0f, 0.30f, 0.06f, 0.60f), 0.65f)
        assertEquals(1, gate.filter(listOf(cut), 16f / 9f).size)
    }

    @Test
    fun sameBoxInCenterStillNeedsConfirmation() {
        val gate = SecondaryFaceGate(minScore = 0.35f)
        val center = DetectorFace(FloatRect(0.40f, 0.30f, 0.52f, 0.60f), 0.65f)
        assertTrue(gate.filter(listOf(center), 16f / 9f).isEmpty())
        // Druhý běh na stejném místě → potvrzeno (beze změny proti 1.7.1).
        assertEquals(1, gate.filter(listOf(center), 16f / 9f).size)
    }

    @Test
    fun hugeOrWeakEdgeBoxesAreStillRejected() {
        val gate = SecondaryFaceGate(minScore = 0.35f)
        val huge = DetectorFace(FloatRect(0f, 0f, 0.6f, 0.95f), 0.9f)
        val weak = DetectorFace(FloatRect(0f, 0.3f, 0.08f, 0.5f), 0.3f)
        assertTrue(gate.filter(listOf(huge, weak), 16f / 9f).isEmpty())
    }
}
