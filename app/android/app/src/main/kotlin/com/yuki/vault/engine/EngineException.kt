package com.yuki.vault.engine

/** 端侧未预期错误；MainActivity 会把它转成平台异常，Dart 侧显示为可读消息。 */
class EngineException(message: String) : Exception(message)
