# 新手必看

新用户首次打开时展示五页原生 Compose 引导：自动采集、快速记账、统计与订阅、支持场景和开始配置。点击「开始使用」或「跳过」可进入账单首页；设置页可通过「重看引导」重新打开。

## 状态和语言

DataStore 沿用 `onboarding_completed`、`onboarding_step` 和 `onboarding_locale`，以兼容旧版引导数据。引导在当前会话中记录翻页：旧版未完成的用户会看到新页面，已完成的用户不重复看到。首次初始化检测已有账单，已有账单的安装直接标记完成。

首次初始化保存系统语言。如果没有已有账单且没有用户保存过的 App 语言选择，就以记录的语言初始化 App 语言；之后跟随 App 内语言设置。

本地日志使用 `step_view`、`step_skip` 和 `completed`，不记录账单内容。

## 权限

引导不会自动请求权限。最后一页点「开启自动记账」，直接进入清衡的设置页并打开自动记账向导；用户在向导里点具体操作后，才跳系统设置或发起授权申请。跳过后可以从设置顶部「自动记账向导」继续。后台运行设置与电池优化白名单也放在顶部，并在权限向导最后一步提供，均不强制开启。麦克风仍在使用语音记账时按需申请。

## 主要文件

- `android/app/src/main/java/com/bookkeeping/app/onboarding/OnboardingPreferences.kt`：状态与语言持久化。
- `android/app/src/main/java/com/bookkeeping/app/onboarding/OnboardingViewModel.kt`：首次显示、完成和重看。
- `android/app/src/main/java/com/bookkeeping/app/onboarding/OnboardingWelcome.kt`：单页内容与响应式布局。
- `android/app/src/main/java/com/bookkeeping/app/ui/navigation/RootNavigation.kt`：页面入口与通知使用权处理。
- `android/app/src/main/java/com/bookkeeping/app/ui/screen/settings/SettingsScreen.kt`：重看入口。
