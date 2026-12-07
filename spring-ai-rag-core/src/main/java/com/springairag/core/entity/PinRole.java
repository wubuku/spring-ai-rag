package com.springairag.core.entity;

/**
 * 置顶常驻文档（Pinned Context）角色枚举，按优先级顺序排列。
 *
 * <p>装配顺序：GUARDRAIL -> PERSONA -> STATE -> EXAMPLE -> CUSTOM。
 * 预算裁剪逆序：EXAMPLE -> CUSTOM -> STATE -> PERSONA；GUARDRAIL 永不静默丢弃。</p>
 */
public enum PinRole {
    GUARDRAIL(1),
    PERSONA(2),
    STATE(3),
    EXAMPLE(4),
    CUSTOM(5);

    private final int assemblyPriority;

    PinRole(int assemblyPriority) {
        this.assemblyPriority = assemblyPriority;
    }

    public int assemblyPriority() {
        return assemblyPriority;
    }
}
