package com.engineerclient.performance

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue

// Owner decision (tech-debt flag "graph-dirty clear"): the pre-mesh result hook drops a section's graph-dirty bit for culled
// columns (C1-4). That was only correct because ChunkCullingFrameMixin forces a graph pass on every mask change; now the hook that
// drops the bit raises it again itself, before Sodium's graph decision, once the mask has grown.
class GraphDirtyOwnerTest {
    @Test fun theDropperRaisesItsOwnBits() {
        val m = Files.readString(Path.of("src/mixin/sodium/ChunkBuildManagerMixin.java")).replace("\r\n", "\n")
        val drop = m.substring(m.indexOf("changes &= ~1;"))
        assertTrue(drop.substring(0, drop.indexOf("return changes;")).contains("this.ec\$droppedDirtyEpoch = CullState.maskEpoch;"),
            "a drop opens a pending window at the current mask epoch")
        val raise = m.substring(m.indexOf("private void ec\$raiseDroppedGraphDirty("))
        val body = raise.substring(0, raise.indexOf("\n   }\n"))
        assertTrue("CullState.growthEpoch > this.ec\$droppedDirtyEpoch" in body && "this.needsGraphUpdate = true;" in body)
        val at = m.substring(0, m.indexOf("private void ec\$raiseDroppedGraphDirty("))
        assertTrue(at.trimEnd().endsWith("@Inject(method = \"prepareRenderTrees\", at = @At(\"HEAD\"), remap = false, require = 1)"),
            "raised before prepareRenderTrees reads needsGraphUpdate (javap: its graph decision is the method's first read)")
    }
}
