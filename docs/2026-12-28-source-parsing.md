# 0.6.10 来源解析整合与验证

开发分支从 aa11ca82 合并 origin/main 的 bfb28aff，沿用主分支版本、模块、发布工作流和原生来源格式。合并前工作区干净。合并时保留详情页的封面、标签和优先搜索，来源管理同时支持规则类型和优先筛选。会话测试清理合成 Cookie，保留重建会话及重新登录的断言。来源请求保留主分支独立的请求体编码和开发分支的二进制请求保护。

## 调用链

BookSourceRepository 导入时检查可移植格式，读回后调用 prepareNativeRules。当前番茄规则含脚本，继续交给 Legado 规则解析器和 Rhino 沙箱。BookSourceEngine 的搜索、发现、详情、目录、正文复用 SourceRuleParsers 解析列表、文本和链接。优先使用已编译的原生节点，依次询问扩展，未命中再调用 LegadoRuleAnalyzer。公开 V1 仍使用 NativeBookSourceRuntime。请求、会话、变量、求值和结果模型沿用原实现。

扩展实现 SourceRuleParser，按来源 ID、目标类型和表达式返回 RuleNode。无法识别时返回 null，已识别但无效时抛出异常。不要在解析器发请求或保存会话。通过 Koin 注册为 SourceRuleParser，多个实现使用不同限定符。正式引擎和向导试读均获取扩展集合。SourceRuleParserTest 演示独立扩展与默认解析器共同处理同一响应。

## 参考来源

2026-12-28T14:27:54.512Z 核验 luanmuc/legado-book-sources 最新正式版 v3.2.38，发布于 2026-12-23T02:07:58Z。从 Release 元数据获取下载链接，两个资源均返回成功，文件名、大小、SHA-256 和 JSON 数组结构通过检查。按来源地址与上一快照比较，新增 179，删除 1，修改 1707。大厂正版 11 条，本次选择其中的番茄小说，含登录入口，规则未变。

| 资源 | 字节 | SHA-256 |
| --- | ---: | --- |
| books.json | 11159901 | 3b8601656582afa87c14f41eff9e099c75e02f937fbb535dd71e043237f9ee2e |
| clean_rules.json | 505864 | 5ac662fa9177098625036bffde2719e5c0eb4a9e5528f5496a75810d323fd1e6 |

## 回归

本地使用 JDK 21、Android SDK 37.2。最终运行时 INKWELL_AUTH_SNAPSHOT 与 INKWELL_LEGADO_MIGRATION_SAMPLE 均指向从上述快照提取的单条番茄 JSON 数组，INKWELL_SOURCE_ORIGIN 与发布工作流一致。快照和辅助脚本只存放在忽略目录。

~~~powershell
.\gradlew.bat --no-configuration-cache --max-workers=4 :core:dependencies --configuration testRuntimeClasspath
.\gradlew.bat --no-configuration-cache --max-workers=4 test :app:assembleRelease :translation-engine:assembleRelease :app:dependencies --configuration releaseRuntimeClasspath --continue
.\gradlew.bat --no-configuration-cache --max-workers=4 test :app:assembleRelease :translation-engine:assembleRelease
.\gradlew.bat --no-configuration-cache --max-workers=4 -I tmp/610-isolated.gradle :app:assembleDebug :app:assembleDebugAndroidTest
adb shell am instrument -w -r -e class com.radium.inkwell.core.source.FanqieDeviceTest com.radium.inkwell.validation.test/androidx.test.runner.AndroidJUnitRunner
~~~

- JVM 共 1727 项通过，core 766、reader 135、app 825、translation-engine 1，无失败、错误或跳过。番茄覆盖搜索高亮、详情、目录、空结果切换入口与正文 429。通用夹具覆盖字段变更、独立扩展、原生优先、异常、缺字段、空正文和详情目录共用响应。确认 403 按主分支退避，解析阶段未增加重试。
- Release 依赖解析、R8、关键 Lint 和两个包的组装通过。本地构建只用于检查，正式签名由标签工作流执行。
- Redmi K90 Ultra，Android 17，独立调试包 com.radium.inkwell.validation。测试组件从应用私有缓存读取单条番茄规则，使用本地拦截响应。正常搜索、空搜索、详情和目录共 3 项通过，应用可启动。未测试真实站点、账号、受保护章节或正式包覆盖安装。
- 应用内更新和翻译引擎下载仍指向上游。此分支的翻译引擎需使用同一 Release 下同签名的 .apk.bin，去掉 .bin 后缀安装。
