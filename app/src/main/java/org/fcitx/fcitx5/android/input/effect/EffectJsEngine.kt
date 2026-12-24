/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.effect

import android.content.Context
import android.util.Log
import com.dokar.quickjs.QuickJs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 通用 JS 特效宿主运行时。
 *
 * 输入法只提供事件信号、几何/颜色参数和通用绘制指令执行器；所有特效状态机、运动学、
 * 路径与颜色生成都写在外部 `.fx.js` 包内。本类不包含任何具体特效风格逻辑。
 */
object EffectJsEngine {
    private const val TAG = "EffectJsEngine"
    private const val MEMORY_LIMIT = 32L * 1024 * 1024
    private const val TIMEOUT_MS = 180L

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val lock = Any()
    private var js: QuickJs? = null
    private var loadedVersion = -1L

    /**
     * JS 侧通用桥接层：只做包注册与调用转发，不包含特效行为。
     * 每个包通过 `fxPackage(meta, api)` 注册，api 可实现：
     * onEvent(event, data) / reset() / plan(event, data) / sample(event, t, data) /
     * render(now, width, height) -> {ops:[...], active:bool}
     */
    private const val PRELUDE = """
var __fxPkgs = {};
function fxPackage(meta, api) {
  if (meta && meta.id) __fxPkgs[meta.id] = api || {};
}
function __fxDispatch(id, ev, jsonText) {
  var p = __fxPkgs[id];
  if (!p || !p.onEvent) return 'null';
  var data = jsonText ? JSON.parse(jsonText) : {};
  var r = p.onEvent(ev, data);
  return JSON.stringify(r === undefined ? null : r);
}
function __fxPlan(id, ev, jsonText) {
  var p = __fxPkgs[id];
  if (!p || !p.plan) return 'null';
  var data = jsonText ? JSON.parse(jsonText) : {};
  var r = p.plan(ev, data);
  return JSON.stringify(r === undefined ? null : r);
}
function __fxSample(id, ev, t, jsonText) {
  var p = __fxPkgs[id];
  if (!p || !p.sample) return 'null';
  var data = jsonText ? JSON.parse(jsonText) : {};
  var r = p.sample(ev, t, data);
  return JSON.stringify(r === undefined ? null : r);
}
function __fxRender(now, width, height) {
  var ops = [];
  var active = false;
  for (var id in __fxPkgs) {
    var p = __fxPkgs[id];
    if (!p || !p.render) continue;
    var r = p.render(now, width, height);
    if (!r) continue;
    if (r.active) active = true;
    if (r.ops && r.ops.length) {
      for (var i = 0; i < r.ops.length; i++) ops.push(r.ops[i]);
    }
  }
  return JSON.stringify({ ops: ops, active: active });
}
function __fxReset() {
  for (var id in __fxPkgs) {
    var p = __fxPkgs[id];
    if (p && p.reset) {
      try { p.reset(); } catch (e) {}
    }
  }
}
function __fxHas(id) { return !!__fxPkgs[id]; }
"""

    /** 构造传给 JS 的 JSON 参数字符串。 */
    fun payload(vararg pairs: Pair<String, Any?>): String = buildJsonObject {
        for ((k, v) in pairs) {
            when (v) {
                null -> put(k, JsonNull)
                is Boolean -> put(k, JsonPrimitive(v))
                is Number -> put(k, JsonPrimitive(v))
                is String -> put(k, JsonPrimitive(v))
                else -> put(k, JsonPrimitive(v.toString()))
            }
        }
    }.toString()

    private fun jsString(value: String): String = JsonPrimitive(value).toString()

    private fun closeLocked() {
        js?.let { try { it.close() } catch (_: Exception) {} }
        js = null
        loadedVersion = -1L
    }

    private fun ensure(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            if (js != null && loadedVersion == EffectStore.version) return
            closeLocked()
            val packages = EffectStore.enabledPackages(app)
            if (packages.isEmpty()) {
                loadedVersion = EffectStore.version
                return
            }
            val q = try {
                QuickJs.create(Dispatchers.Default)
            } catch (e: Exception) {
                Log.w(TAG, "QuickJs create failed", e)
                return
            }
            q.memoryLimit = MEMORY_LIMIT
            q.evaluationTimeoutMillis = TIMEOUT_MS
            try {
                runBlocking {
                    q.evaluate<Any?>(PRELUDE)
                    for (pkg in packages) {
                        try {
                            q.evaluate<Any?>(pkg.rawJs)
                        } catch (e: Exception) {
                            Log.w(TAG, "load package ${pkg.id} failed", e)
                        }
                    }
                }
                js = q
                loadedVersion = EffectStore.version
            } catch (e: Exception) {
                Log.w(TAG, "init effect runtime failed", e)
                try { q.close() } catch (_: Exception) {}
            }
        }
    }

    private fun evalString(context: Context, code: String): String? {
        ensure(context)
        val q = js ?: return null
        return try {
            runBlocking { q.evaluate<String>(code) }
        } catch (e: Exception) {
            Log.w(TAG, "js eval failed: ${e.message}")
            null
        }
    }

    private fun parseObject(raw: String?): JsonObject? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return try {
            json.parseToJsonElement(raw) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }

    /** 导入时校验：脚本可执行且成功通过 fxPackage 注册了自身 id。 */
    fun validate(pkg: EffectPackage, source: String) {
        val q = try {
            QuickJs.create(Dispatchers.Default)
        } catch (e: Exception) {
            throw EffectFormatException("无法创建 JS 校验环境：${e.message}")
        }
        try {
            q.memoryLimit = MEMORY_LIMIT
            q.evaluationTimeoutMillis = 500
            runBlocking {
                q.evaluate<Any?>(PRELUDE)
                q.evaluate<Any?>(source)
                val ok = q.evaluate<String>("__fxHas(${jsString(pkg.id)}) ? 'true' : 'false'")
                if (ok != "true") throw EffectFormatException("脚本没有调用 fxPackage 注册声明的 id")
            }
        } catch (e: EffectFormatException) {
            throw e
        } catch (e: Exception) {
            throw EffectFormatException("JS 校验失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            try { q.close() } catch (_: Exception) {}
        }
    }

    fun dispatch(context: Context, pkgId: String, event: String, data: String = "{}") {
        evalString(
            context,
            "__fxDispatch(${jsString(pkgId)},${jsString(event)},${jsString(data)})"
        )
    }

    fun plan(context: Context, pkgId: String, event: String, data: String = "{}"): JsonObject? =
        parseObject(
            evalString(
                context,
                "__fxPlan(${jsString(pkgId)},${jsString(event)},${jsString(data)})"
            )
        )

    fun sample(
        context: Context,
        pkgId: String,
        event: String,
        t: Double,
        data: String = "{}"
    ): JsonObject? =
        parseObject(
            evalString(
                context,
                "__fxSample(${jsString(pkgId)},${jsString(event)},$t,${jsString(data)})"
            )
        )

    /** 渲染当前所有活动特效，返回 `{ops:[...], active:bool}`。 */
    fun render(context: Context, now: Long, width: Int, height: Int): JsonObject? =
        parseObject(evalString(context, "__fxRender($now,$width,$height)"))

    fun reset(context: Context) {
        evalString(context, "__fxReset()")
    }
}
