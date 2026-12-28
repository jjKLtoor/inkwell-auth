package com.radium.inkwell.core.source

/**
 * 来源声明中的顶层规则扩展。只把表达式转换成已有求值树，网络、变量与脚本仍由引擎管理。
 * 不识别时返回 null，已识别但格式错误时抛异常，由调用阶段记录。实现会被并发调用。
 */
fun interface SourceRuleParser {
    enum class Target { LIST, FIELD }

    fun parse(sourceId: String, target: Target, expression: String): RuleNode?
}

/** 保留原生预编译结果。其余规则按注册顺序匹配一次，未命中时使用带缓存的 Legado 解析器。 */
internal class SourceRuleParsers(extensions: List<SourceRuleParser>) {
    private val parsers = extensions.toList()

    fun resolve(ctx: EvalContext, target: SourceRuleParser.Target, expression: String): RuleNode {
        val prepared = when (target) {
            SourceRuleParser.Target.LIST -> ctx.nativeRules?.list(expression)
            SourceRuleParser.Target.FIELD -> ctx.nativeRules?.field(expression)
        }
        return prepared
            ?: parsers.firstNotNullOfOrNull { it.parse(ctx.js.sourceKey, target, expression) }
            ?: LegadoRuleAnalyzer.analyze(expression)
    }
}
