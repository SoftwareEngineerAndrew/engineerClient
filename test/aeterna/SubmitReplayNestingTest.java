package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// Nested entity submits (passengers, rendered children): every beginRecord pushes the outer state and every endRecord restores
// it, including submits that did not start recording; the old stack pushed only while recording but popped on every recorded
// end, so a non-recording inner submit left the outer record stranded.
class SubmitReplayNestingTest {
   @Test
   void outerStateSurvivesNonRecordingInnerSubmits() {
      SubmitReplay.OuterStack s = new SubmitReplay.OuterStack();
      Object outerRecord = new Object();
      Object outerRecorder = new Object();
      s.push(null, null);
      for (int i = 0; i < 20; i++) {
         s.push(outerRecord, outerRecorder);
         assertTrue(s.holdsRecorder(outerRecorder));
         assertTrue(s.pop());
         assertSame(outerRecord, s.record());
         assertSame(outerRecorder, s.recorder());
         s.clearTop();
      }
      assertEquals(1, s.depth);
      assertFalse(s.holdsRecorder(outerRecorder));
      assertTrue(s.pop());
      assertFalse(s.pop(), "unbalanced end restores nothing");
   }

   @Test
   void mixinEndsEveryRecordItBegins() throws Exception {
      ClassNode c = new ClassNode();
      try (InputStream in = getClass().getClassLoader().getResourceAsStream("io/github/aeterna/mixin/EntityRenderDispatcherSubmitMixin.class")) {
         new ClassReader(in.readAllBytes()).accept(c, ClassReader.SKIP_FRAMES);
      }
      MethodNode m = c.methods.stream().filter(x -> x.name.contains("replaySubmit")).findFirst().orElseThrow();
      int begin = -1;
      int ends = 0;
      AbstractInsnNode[] insns = m.instructions.toArray();
      for (int i = 0; i < insns.length; i++) {
         if (insns[i] instanceof MethodInsnNode mi && mi.owner.endsWith("SubmitReplay")) {
            if (mi.name.equals("beginRecord")) {
               begin = i;
            } else if (mi.name.equals("endRecord")) {
               ends++;
               // no comparison guards the end (the old code skipped it when the collector came back unchanged)
               assertFalse(insns[i - 3] instanceof JumpInsnNode || insns[i - 4] instanceof JumpInsnNode, "endRecord must be unconditional");
            }
         }
      }
      assertTrue(begin >= 0 && ends >= 1);
   }
}
