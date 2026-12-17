# Moxtu — Lsky Pro+ Android 客户端与任务奖励主题

本仓库包含两个相互配合的部分：

- **Moxtu Android 客户端**：面向 Lsky Pro+ API v1 / v2 的原生 Android 客户端。
- **任务奖励主题**：基于 Lsky Pro+ `v2.5.2` 的独立任务主题，提供广告、图片分享和连续签到任务。

## 分支说明

| 分支 | 内容 |
| --- | --- |
| `main` | Android 客户端源码 |
| `task-theme` | 任务主题源码（PHP 主题、SQL 迁移、Vue 前端源码） |

## Android 客户端

### 主要功能

- 支持官方图床与第三方图床，兼容 Lsky API v1 / v2。
- 图片上传、任务队列、图库、相册、广场及图片分享。
- 账号登录、个人资料、角色组与容量、套餐、订单、访问令牌和服务工单。
- 任务中心（官方图床或启用兼容任务主题的第三方 API v2 图床）：
  - 广告任务：点击广告图片打开链接，按服务端倒计时领奖。
  - 图片分享任务：先上传图片，再创建公开分享并核验领奖。
  - 连续签到任务：显示连续天数、目标天数和今日签到状态。
- 任务会话、重复提交保护和奖励结果以服务端为准；切换站点或退出登录会清理本地任务页面状态。
- 使用 Android Keystore 加密保存站点会话，支持账号密码和个人访问令牌登录。

### 环境要求

- JDK 17
- Android SDK 36（`compileSdk` / `targetSdk` 36）
- Android 8.0+（`minSdk` 26）
- Gradle Wrapper 8.13

### 构建与测试

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

Windows 使用 `gradlew.bat`。Debug APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`，Release APK 输出到 `app/build/outputs/apk/release/app-release.apk`。

发布构建需要签名目录，可通过环境变量 `MOXTU_SIGNING_DIR` 或 Gradle 属性 `-PmoxtuSigningDir=...` 指定。目录内需要：

- `moxtu-release.jks`
- `release.properties`，包含 `storePassword` 和 `keyPassword`

签名别名固定为 `moxtu`。

### 任务中心接入规则

- 官方图床登录后直接显示“任务中心”入口；第三方 API v2 站点在进入“我的”页时通过同源 `GET /api/moxtu/access` 自动探测，启用兼容任务主题后显示入口。
- 第三方站点需要运行兼容的 Lsky Pro+ `v2.5.2`、API v2、PostgreSQL，并已完成任务主题安装和迁移；未启用任务主题的站点不会显示入口，且不影响其他功能。
- 第三方站点的 Web 前端目前按根路径部署验证；子路径部署时，App 的 API 请求会保留路径前缀，但主题静态资源需要单独验证。
- 只有当前角色组为系统默认组的登录用户可以参与任务。
- 使用个人访问令牌接入任务接口时，令牌需要具备完整权限（`*`）；账号登录获得的令牌可直接使用。
- 奖励临时角色组生效期间，默认组资格会暂时失效，任务页会提示恢复默认组后继续参与。
- 广告链接仅接受 `http` / `https`；Android 官方图床默认要求 HTTPS，明文 HTTP 需要显式允许。
- 图片上传和图片分享继续使用 Lsky 现有 `/api/v2/upload` 与 `/api/v2/user/shares`，任务最终状态由 `/api/moxtu` 核验。

## 任务奖励主题

### 功能

- 独立主题 ID：`moxtu`，不修改系统默认主题。
- 后台任务配置：
  - 类型：广告（`ad`）、图片分享（`share`）、连续签到（`checkin`）
  - 周期：单次、每日、每周、每月
  - 生效时间、排序、启用状态和领取次数限制
  - 广告图片、标题、文字、链接和服务端倒计时
  - 分享任务要求的新图片数量
  - 签到任务的连续目标天数
- 奖励类型：
  - 容量奖励：写入 Lsky 用户容量表
  - 角色组奖励：使用独立奖励角色组，可配置并发上传和每分钟上传限制
  - 组合奖励：容量 + 角色组
- 奖励账本、幂等键、领取周期唯一约束和事务处理，避免重复发奖。
- 任务验签在服务端完成：广告倒计时、分享创建时间与图片归属、签到连续天数均不由客户端状态单独决定。

### 目录结构

`task-theme` 分支包含：

```text
theme-src/moxtu/
├── MoxtuTheme.php
├── MoxtuController.php
├── controllers/
│   ├── AdminTaskController.php
│   ├── TaskController.php
│   └── TaskRewardController.php
├── migrations/
│   ├── 001_tasks.sql
│   ├── 002_task_precision.sql
│   └── 003_task_types.sql
└── views/
    └── index.blade.php

theme-web/src/
├── api/moxtu.ts
├── components/Sidebar.vue
├── router/routes/user.ts
├── stores/config.ts
└── views/user/task/
    ├── IndexView.vue
    └── AdminView.vue
```

### 部署主题

以下步骤以 Lsky Pro+ `v2.5.2`（PHP 8.3 / Laravel 12 / PostgreSQL）为例。

1. 将 `theme-src/moxtu` 复制到 Lsky 的 `themes/moxtu`。
2. 将 `theme-web/src` 中的文件覆盖到 Lsky `v2.5.2` 的 `web/src` 对应位置，并设置前端构建环境变量：

   ```dotenv
   VITE_APP_TITLE="{{ \App\Facades\ThemeService::getTheme('moxtu')->getSettings('title') }}"
   VITE_APP_API_URL=/api/v2
   VITE_APP_ICON_URL="{{ \App\Facades\ThemeService::getTheme('moxtu')->getSettings('icon_url') }}"
   VITE_APP_KEYWORDS="{{ \App\Facades\ThemeService::getTheme('moxtu')->getSettings('keywords') }}"
   VITE_APP_DESCRIPTION="{{ \App\Facades\ThemeService::getTheme('moxtu')->getSettings('description') }}"
   VITE_APP_DEFAULT_LOCALE=zh-CN
   VITE_MOXTU_API_URL=/api/moxtu
   ```

   使用 Vite 构建前端，将 `dist/assets` 复制到 `themes/moxtu/assets`，并生成 `themes/moxtu/views/index.blade.php`。不要覆盖 `app/Themes/Default`；构建前确认 Lsky 的构建脚本不会自动替换默认主题资源。

3. 在 PostgreSQL 中按顺序执行迁移，并确保数据库已备份：

   ```bash
   psql -v ON_ERROR_STOP=1 -f themes/moxtu/migrations/001_tasks.sql
   psql -v ON_ERROR_STOP=1 -f themes/moxtu/migrations/002_task_precision.sql
   psql -v ON_ERROR_STOP=1 -f themes/moxtu/migrations/003_task_types.sql
   ```

4. 在 Lsky 后台启用 `moxtu` 主题，并确认 `public/assets` 指向 `../themes/moxtu/assets`。
5. 在后台任务管理页面创建任务、配置广告素材和奖励规则。

### 任务数据表

- `moxtu_tasks`：任务配置
- `moxtu_task_claims`：任务会话和领取记录
- `moxtu_reward_ledger`：奖励发放与回收账本
- `moxtu_task_checkins`：连续签到记录

### 主题接口

用户接口使用 Sanctum 登录令牌；使用个人访问令牌接入时，需要授予完整权限（`*`）：

```text
GET  /api/moxtu/access
GET  /api/moxtu/tasks
GET  /api/moxtu/tasks/{id}
GET  /api/moxtu/tasks/history
POST /api/moxtu/tasks/{id}/ad-session
POST /api/moxtu/tasks/{id}/click
POST /api/moxtu/tasks/{id}/complete
POST /api/moxtu/tasks/{id}/share-session
POST /api/moxtu/tasks/{id}/share-complete
POST /api/moxtu/tasks/{id}/check-in
```

管理接口位于 `/api/moxtu/admin`，在登录态之外额外校验管理员身份。

## 升级与兼容

- 升级 Lsky 前备份数据库、`user_groups`、`user_capacities`、任务相关表、图片文件、主题目录和主题配置。
- 升级后检查 `ThemeAbstract`、`User`、`Group`、上传中间件和 `photos` / `shares` 字段，再启用新版本主题。
- 任务数据使用独立表，但与 Lsky 的用户、角色组、容量、图片和分享表存在关联；升级后需要回归任务领取、分享核验、容量到期和角色组恢复逻辑。

## 安全说明

- 仓库不包含服务器凭证、私钥、签名密码、生产 `.env` 或数据库备份。
- 任务会话令牌只保存哈希；奖励使用幂等键和数据库唯一约束。
- 广告内容按纯文本处理，链接只允许 `http` / `https`，管理员不能执行任意脚本。
- 任务奖励和角色组变更都应在服务端校验登录状态、默认组资格、周期限制和奖励有效期。
