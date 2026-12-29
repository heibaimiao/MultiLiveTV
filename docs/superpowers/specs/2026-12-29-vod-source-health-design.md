# 点播源运行时健康与换线

- 日期：2026-12-29
- 状态：已批准并落地（Apple / Android 客户端）
- 范围：Apple / Android 客户端点播。不改 `flag` / `sources.json`。Go / Web 本轮不做运行时健康。
- 相关：直播 URL 一小时冷却已落地；本文把同等语义接到点播，并补上「接口活着、CDN 404」缺口。

## 1. 现状

点播失败有两类，现在只处理了第一类。

| 层 | 现象 | 现有处理 |
| --- | --- | --- |
| 采集 | 列表 / 搜索 / 详情 HTTP 失败 | `SourceHealthStore`：连续 5 次 → 不健康，1 小时内搜索/首页跳过，到期探测，成功恢复。不改 `enabled` |
| 取播 | m3u8/mp4 404、探测失败、起播超时 | `VodMediaProbe` + `VodPlaybackFailover` 最多 4 条直链。**不记冷却**。暴风这类源每次都会再打死链 |
| 配置 | 整站 403/500/SSL | `flag=1` 或换基址（已做，人工） |

缺口：

1. 探测失败 / 播放失败不写入健康，下一集、下一部仍优先同一条死 CDN。
2. `candidates()` 只按权重，不跳过冷却 URL。
3. 采集健康与取播健康混为一谈会误伤：暴风 API 正常，片子经常 404。
4. 用户点重试应立刻再打，不能等一小时。

## 2. 方案对比

**A. 只在换线时跳过刚失败的 URL**  
实现最小。同一进程里下一部片子仍会打同一 CDN。

**B. 采集健康 + 取播 URL 冷却 + 源级取播降权（推荐）**  
采集沿用现有 5 次 / 1 小时。取播按 URL 冷却 1 小时（与直播相同）。同一 `sourceId` 短时间多条 URL 失败则降权，换线时排到后面。不关源。

**C. 服务端健康 API + 持久化**  
多端共享，杀进程仍生效。要后端、存储、时钟同步。超出本轮。

推荐 **B**：和已落地的直播冷却同一套时间语义，覆盖暴风，客户端可测，不改配置契约。

## 3. 逻辑

时间常数与直播对齐：`cooldown = 1h`。全部进程内，杀进程即清空。

### 3.1 采集层（已有，保持）

触发：`SourceCollector` list / search / detail 抛错。  
阈值：5。  
效果：`shouldCollect=false` 一小时；到期 `healthScore = -20` 允许探测；成功清零。  
全部源都在冷却时仍请求，避免首页空。

### 3.2 取播 URL 层（新增）

键：规范化后的媒体 URL（去 `$源名` 尾巴，与直播 `LivePlayback.stripSourceTag` 相同）。  
触发：`VodMediaProbe` 判定不可播，或播放器起播失败 / 超时。  
阈值：**1 次**（探测已经证明这条链挂了）。  
效果：该 URL 一小时内不进入 `candidates()`；到期自动再进候选。  
成功：探测通过且起播 ready → `recordSuccess`，立刻可再用。  
用户「重试」：清当前候选列表里的 URL 冷却，从第一条再走。

实现上复用直播的 `LiveStreamHealthStore`（或抽 `MediaURLHealthStore` 供直播/点播共用），禁止再造一套 1 小时表。

### 3.3 源级取播降权（新增）

键：`sourceId`。与采集 `SourceHealthStore` **分开计数**（`playFailCount`）。

规则：

- 该源一条直链探测/播放失败 → `playFailCount++`
- `playFailCount >= 3`（同一进程）→ 该源取播不健康，`playScore` 再减 `unhealthyPenalty`（200）
- 换线排序：权重 + 采集健康分 + 取播健康分
- `candidates()` 仍可包含该源其他未冷却 URL（暴风偶尔有活的），只是排在后面
- 该源任一直链成功 → `playFailCount = 0`
- 满 1 小时未成功 → 允许重新按原权重参与（与采集探测窗口相同），避免永远垫底

不把取播失败记进采集 `recordFailure`：否则搜索会被暴风拖死，尽管 API 是 200。

### 3.4 换线候选

```
candidates(playSources, selected, episode):
  1. 选中线路当前集（即使用户选了云播页，也先试用户选择）
  2. 其余线路按 effectivePlayScore 降序
  3. 只要直链（现有 isDirectMediaURL）
  4. 丢掉仍在 URL 冷却中的地址
  5. 截断 maxCandidates=4
  6. 若过滤后只剩用户所选且它也在冷却：仍保留所选（用户明确点了这条）
```

探测失败：记 URL 冷却 + 源 playFail，立刻 `nextIndex`。  
播放失败：同上。  
不要在换线循环里同步打全部源的详情接口。

### 3.5 明确不做

- 不自动改 `sources.json` / `flag` / `enabled`
- 不把健康同步到 Go / Web（本轮）
- 不持久化到磁盘
- 不因单集 404 把整站从搜索里摘掉
- 不解析云播 HTML；云播仍不进自动换线（现有规则）

## 4. 数据流

```
详情 playSources（权重 + 可播性）
        │
        ▼
用户选线 / 默认最高分直链
        │
        ▼
VodMediaProbe ──失败──► URL 冷却 1h + source playFail
        │成功
        ▼
播放器起播 ──失败──► 同上，换下一条未冷却直链
        │ready
        ▼
URL success + source playFail=0
```

搜索/首页仍只看采集健康，不看 URL 冷却。

## 5. 测试

Apple `verify-client-logic.swift`、Android `:core:test`：

1. 一条 m3u8 失败后，同集 `candidates()` 不再包含它；1 小时后重新出现。
2. 同一 `sourceId` 3 条 URL 失败后，该源线路排到健康源后面；其中一条成功则恢复排序。
3. 采集 5 连败仍只影响 `shouldCollect`，不写入 URL 表。
4. 取播 3 连败不影响 `shouldCollect`（搜索仍打该源）。
5. 重试清除当前候选 URL 冷却。
6. 现有「官方线权重大于 MacCMS」排序不被取播惩罚打乱到官方线掉到 CMS 后面——官方 `ticket` 失败不走 URL 冷却（无直链）；仅 `direct` 记 URL。

## 6. 落地顺序

1. 抽出或复用 `MediaURLHealthStore`（直播已有实现）。
2. `VodPlaybackFailover.candidates` 跳过冷却 URL。
3. Player 探测失败 / 起播失败 / ready 接 recordFailure / recordSuccess。
4. 源级 `playFailCount` 接入 `effectivePlayScore`。
5. 重试清冷却。
6. 单测。

不改配置文件，不改 Go API。
