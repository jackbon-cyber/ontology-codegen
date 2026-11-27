package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.Generator;
import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.spring.SpringGenerator;
import com.example.border.ontology.model.ActionTypeDef;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Action 执行层生成器。
 *
 * <p>为每个 Action Type 产出执行入口（{@code <Action>Executor}）与事务段
 * （{@code <Action>Transaction}），并产出一个统一的 {@code ActionController}
 * 与提案—审批通道的 {@code ActionProposalController}。
 *
 * <p><b>Task 8a</b>：执行入口含前四道校验（参数 → 目标 → 规则 → 权限）与 R3 闸门；
 * 事务段已生成并承载事务边界。
 *
 * <p><b>Task 8b</b>：事务段内填充副作用应用、分支路由与事件发布三步；
 * 并产出配套的副作用应用器、分支路由器、事件发布器、函数实参适配层，
 * 以及分支未命中异常与分支 / 事件的共享声明类型。
 *
 * <p><b>Task 8c</b>：产出治理四表的实体、仓储与服务（待办、审批单、提案、审计、幂等），
 * JSON 编解码器，角色审批权限投影，以及提案—审批通道的控制器与执行入口契约。
 */
public final class ActionGenerator implements Generator {

  @Override
  public String name() {
    return "action";
  }

  @Override
  public void generate(GeneratorContext ctx) throws IOException {
    // 共享类型与共用组件 —— 每个动作一份，不重复产出。
    write(
        ctx,
        packagePath() + OutcomeSpecTemplate.BRANCH_SPEC + ".java",
        OutcomeSpecTemplate.renderBranchSpec(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + OutcomeSpecTemplate.EVENT_SPEC + ".java",
        OutcomeSpecTemplate.renderEventSpec(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + OutcomeSpecTemplate.FOLLOW_UP_SPEC + ".java",
        OutcomeSpecTemplate.renderFollowUpSpec(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + "BranchUnmatchedException.java",
        OutcomeRouterTemplate.renderException(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + "ActionEventPublisher.java",
        EventPublisherTemplate.render(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + "ActionFunctionInvokers.java",
        EffectsApplierTemplate.renderFunctionInvokers(ctx.ontology()),
        ctx.descriptorSourcePath());

    // 8c：治理四表与提案—审批通道的共享件。
    write(
        ctx,
        packagePath() + "ActionJsonCodec.java",
        ActionJsonTemplate.render(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + ApprovedActionExecutorTemplate.INTERFACE + ".java",
        ApprovedActionExecutorTemplate.render(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + "ActionApprovalPermissions.java",
        ApprovalTemplate.renderRolePermissions(ctx),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + ApprovalTemplate.APPROVAL_TRACE + ".java",
        ApprovalTemplate.renderApprovalTrace(),
        ctx.descriptorSourcePath());

    // 8c：待办（pending_action 表）。
    write(
        ctx,
        packagePath() + PendingActionTemplate.ENTITY + ".java",
        PendingActionTemplate.renderEntity(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + PendingActionTemplate.REPOSITORY + ".java",
        PendingActionTemplate.renderRepository(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + PendingActionTemplate.SERVICE + ".java",
        PendingActionTemplate.renderService(),
        ctx.descriptorSourcePath());

    // 8c：审批单（approval_request 表）。
    write(
        ctx,
        packagePath() + ApprovalTemplate.ENTITY + ".java",
        ApprovalTemplate.renderEntity(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + "ApprovalRequestRepository.java",
        ApprovalTemplate.renderRepository(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + ApprovalTemplate.SERVICE + ".java",
        ApprovalTemplate.renderService(),
        ctx.descriptorSourcePath());

    // 8c：提案（action_proposal 表）。
    write(
        ctx,
        packagePath() + ApprovalTemplate.PROPOSAL_ENTITY + ".java",
        ApprovalTemplate.renderProposalEntity(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + ApprovalTemplate.PROPOSAL_REPOSITORY + ".java",
        ApprovalTemplate.renderProposalRepository(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + ApprovalTemplate.PROPOSAL_SERVICE + ".java",
        ApprovalTemplate.renderProposalService(),
        ctx.descriptorSourcePath());

    // 8c：审计（action_audit 表）。
    write(
        ctx,
        packagePath() + AuditTemplate.ENTITY + ".java",
        AuditTemplate.renderEntity(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + AuditTemplate.REPOSITORY + ".java",
        AuditTemplate.renderRepository(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + AuditTemplate.SERVICE + ".java",
        AuditTemplate.renderService(),
        ctx.descriptorSourcePath());

    // 8c：幂等（idempotency_record 表）。
    write(
        ctx,
        packagePath() + IdempotencyTemplate.ENTITY + ".java",
        IdempotencyTemplate.renderEntity(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + IdempotencyTemplate.REPOSITORY + ".java",
        IdempotencyTemplate.renderRepository(),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + IdempotencyTemplate.SERVICE + ".java",
        IdempotencyTemplate.renderService(),
        ctx.descriptorSourcePath());

    for (ActionTypeDef action : ctx.ontology().actionTypes().values()) {
      String source = ctx.provenancePath(action.sourceFile());

      write(
          ctx,
          packagePath() + ActionExecutorTemplate.executorClassName(action.id()) + ".java",
          ActionExecutorTemplate.render(ctx, action),
          source);

      write(
          ctx,
          packagePath() + ActionExecutorTemplate.transactionClassName(action.id()) + ".java",
          ActionExecutorTemplate.renderTransaction(ctx, action),
          source);

      write(
          ctx,
          packagePath() + EffectsApplierTemplate.applierClassName(action.id()) + ".java",
          EffectsApplierTemplate.render(ctx, action),
          source);

      write(
          ctx,
          packagePath() + OutcomeRouterTemplate.routerClassName(action.id()) + ".java",
          OutcomeRouterTemplate.render(ctx, action),
          source);
    }

    write(
        ctx,
        packagePath() + "ActionController.java",
        ActionControllerTemplate.render(ctx),
        ctx.descriptorSourcePath());
    // 执行入口注册表 —— 动作 id → 执行入口的唯一查找点。
    write(
        ctx,
        packagePath() + ActionExecutorRegistryTemplate.CLASS_NAME + ".java",
        ActionExecutorRegistryTemplate.render(ctx),
        ctx.descriptorSourcePath());
    // 治理查询与待办执行入口。
    write(
        ctx,
        packagePath() + GovernanceControllerTemplate.CLASS_NAME + ".java",
        GovernanceControllerTemplate.render(ctx),
        ctx.descriptorSourcePath());
    // 全局异常处理器 —— 归 Action 生成器产出，因为它处理的全是 Action 契约层的异常，
    // 放在这里可保证「产出本文件时被引用的异常类一定也在同一批产出里」。
    write(
        ctx,
        packagePath() + ExceptionHandlerTemplate.CLASS_NAME + ".java",
        ExceptionHandlerTemplate.render(ctx),
        ctx.descriptorSourcePath());
    write(
        ctx,
        packagePath() + "ActionProposalController.java",
        ApprovalTemplate.renderProposalController(ctx),
        ctx.descriptorSourcePath());
  }

  /** 生成物相对于 {@code generated/} 的包目录。 */
  private static String packagePath() {
    return SpringGenerator.BASE_PACKAGE.replace('.', '/') + "/action/";
  }

  /** 写出一个生成文件（首行为溯源标记）。 */
  private static void write(
      GeneratorContext ctx, String relativePath, String content, String source) throws IOException {
    Path target = ctx.generatedRoot().resolve(relativePath);
    Files.createDirectories(target.getParent());
    // 复用 SpringGenerator 的写盘路径 —— 溯源首行与「extension 目录永不触碰」的约定保持一致。
    SpringGenerator.write(ctx, relativePath, content, source);
  }
}
