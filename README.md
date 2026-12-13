# MajoStimme

**The Voice of the Witch** — Android 本地角色语音合成应用。

当前开发目标：MajoStimme 1.1.0。现有 v1.0.0-beta 发布版本保持不变；1.1.0 在独立开发分支中迭代。

## 当前基础能力
- 15 个角色模型目录识别
- 从手机文件选择器导入 ZIP 模型包
- 本地 ONNX Runtime 推理
- 日语文本前端（OpenJTalk）
- 语音播放与 WAV 导出

## 1.1.0 规划
- 角色页：导入 ZIP、已安装模型列表、模型菜单与删除确认
- 单角色语音页：模型信息、文本输入、参数菜单、横向底部操作栏
- 生成后试听与分享/导出入口
- 用户页、收藏、使用记录与设置
- 深浅主题、免责声明和模型完整性检查
- 更新应用名称与启动视觉

## 模型包
模型文件不提交到 Git 仓库。模型包下载地址将在获得可公开分享的 ZIP 链接后补充。

## 开发说明
Android 工程使用 Kotlin、AndroidX、ONNX Runtime Android 和 OpenJTalk。模型文件应按 models/<role>/model.onnx 与 models/<role>/config.json 组织。
