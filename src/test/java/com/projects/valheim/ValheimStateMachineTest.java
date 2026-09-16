package com.projects.valheim;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.projects.valheim.ValheimStateMachine.Announcement;
import com.projects.valheim.ValheimStateMachine.State;
import org.junit.jupiter.api.Test;


class ValheimStateMachineTest {

  @Test
  void firstObservationOnlySetsABaseline() {
    final ValheimStateMachine down = new ValheimStateMachine(2);
    assertEquals(Announcement.NONE, down.observe(false));
    assertEquals(State.DOWN, down.state());

    final ValheimStateMachine up = new ValheimStateMachine(2);
    assertEquals(Announcement.NONE, up.observe(true));
    assertEquals(State.UP, up.state());
  }

  @Test
  void aSteadyServerNeverAnnounces() {
    final ValheimStateMachine machine = new ValheimStateMachine(2);
    machine.observe(true);
    for (int i = 0; i < 20; i++) {
      assertEquals(Announcement.NONE, machine.observe(true));
    }
    assertEquals(State.UP, machine.state());
  }

  @Test
  void aSteadyDeadServerNeverAnnounces() {
    final ValheimStateMachine machine = new ValheimStateMachine(2);
    machine.observe(false);
    for (int i = 0; i < 20; i++) {
      assertEquals(Announcement.NONE, machine.observe(false));
    }
    assertEquals(State.DOWN, machine.state());
  }

  @Test
  void recoveryAnnouncesImmediately() {
    final ValheimStateMachine machine = new ValheimStateMachine(2);
    machine.observe(false);    assertEquals(Announcement.WENT_UP, machine.observe(true));
    assertEquals(State.UP, machine.state());
  }

  @Test
  void oneDroppedPacketDoesNotDeclareTheServerDown() {
    final ValheimStateMachine machine = new ValheimStateMachine(2);
    machine.observe(true);    assertEquals(Announcement.NONE, machine.observe(false));
    assertEquals(State.UP, machine.state());
    assertEquals(Announcement.NONE, machine.observe(true));
    assertEquals(State.UP, machine.state());
  }

  @Test
  void twoConsecutiveMissesDeclareTheServerDown() {
    final ValheimStateMachine machine = new ValheimStateMachine(2);
    machine.observe(true);    assertEquals(Announcement.NONE, machine.observe(false));
    assertEquals(Announcement.WENT_DOWN, machine.observe(false));
    assertEquals(State.DOWN, machine.state());
    assertEquals(2, machine.consecutiveFailures());
  }

  @Test
  void fullFlapCycleAnnouncesOncePerDirection() {
    final ValheimStateMachine machine = new ValheimStateMachine(2);
    machine.observe(false);    assertEquals(Announcement.WENT_UP, machine.observe(true));
    assertEquals(Announcement.NONE, machine.observe(true));
    assertEquals(Announcement.NONE, machine.observe(false));
    assertEquals(Announcement.WENT_DOWN, machine.observe(false));
    assertEquals(Announcement.NONE, machine.observe(false));
    assertEquals(Announcement.WENT_UP, machine.observe(true));
  }

  @Test
  void restoredStateSkipsTheSilentBaseline() {
    final ValheimStateMachine machine = new ValheimStateMachine(2);
    machine.restore(State.DOWN);
    assertEquals(State.DOWN, machine.state());
    assertEquals(Announcement.WENT_UP, machine.observe(true));
  }

  @Test
  void debounceThresholdIsNeverBelowOne() {
    final ValheimStateMachine machine = new ValheimStateMachine(0);
    machine.observe(true);
    assertEquals(Announcement.WENT_DOWN, machine.observe(false));
  }
}
