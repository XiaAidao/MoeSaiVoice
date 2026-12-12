# MoeSai Voice Android starter

这是可由 GitHub Actions 构建的 Android 基础工程，包名为 `com.example.moesaivoice`。

## 当前已实现
- 15 个角色选择列表
- 从手机文件选择器导入 `MoeSai_Android_Package.zip`
- 从 ZIP 中提取 `models/<role>/model.onnx` 和 `config.json`
- 本地检查 15 个角色模型文件是否齐全
- 已加入 ONNX Runtime Android 依赖

## 尚未实现（不能把当前版本当作完整配音软件）
- VITS 日语文本前端 / OpenJTalk 音素与声调处理
- 动态 ONNX 输入张量的实际推理
- WAV/MP3 音频合成与导出
- 中文到日语翻译

需要先核对实际 ONNX 模型的输入/输出名称、类型和维度，以及对应配置中的 symbols、音素前端设置，再接入推理代码。模型 ZIP 不应提交到 GitHub 仓库。
