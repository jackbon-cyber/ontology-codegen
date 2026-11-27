package com.example.border.ontology.model;

import java.util.List;

/** 分支：一个条件 + 待办 + 审批 + 事件。 */
public record OutcomeBranch(
    ConditionDef when,
    List<PendingActionDef> pendingActions,
    List<RequiredApprovalDef> requiredApproval,
    List<EventDef> events) {

  public OutcomeBranch {
    pendingActions = pendingActions == null ? List.of() : List.copyOf(pendingActions);
    requiredApproval = requiredApproval == null ? List.of() : List.copyOf(requiredApproval);
    events = events == null ? List.of() : List.copyOf(events);
  }
}
