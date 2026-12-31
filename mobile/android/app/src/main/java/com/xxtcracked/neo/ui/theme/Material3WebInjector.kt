package com.xxtcracked.neo.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.json.JSONObject

/**
 * Generates an Android-only Material 3 Expressive CSS & Motion override injected into the shared
 * ``web/`` control panel WebView at runtime.
 *
 * - Replaces ALL Windows 11 Fluent animations/easings with Google Material 3 Expressive motion
 *   tokens (Emphasized Decelerate, Emphasized Accelerate, Standard Spring) and Fade-Through curves.
 * - Guarantees smooth native touch scrolling inside the Android BottomSheet WebView.
 * - Leaves ``web/`` completely untouched on disk so Windows & future cross-platform updates stay intact.
 */
object Material3WebInjector {

    private fun Color.hex(): String {
        val argb = toArgb()
        return "#%02x%02x%02x".format((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF)
    }

    private fun Color.rgbCsv(): String {
        val argb = toArgb()
        return "${(argb shr 16) and 0xFF}, ${(argb shr 8) and 0xFF}, ${argb and 0xFF}"
    }

    fun buildDocumentStartHideWindowsJs(): String {
        val earlyCss = """
            #appearanceCard, #wallpaperCard, #aiSettingsSubViewHead,
            .app-header, .tab-bar, .url-bar, .desktop-only,
            #mobileNavCard,
            #rowAgyCustomPath, #rowClaudeCustomPath, #rowCodexCustomPath,
            #btnInstallAgy, #btnUninstallAgy,
            #btnInstallClaude, #btnUninstallClaude,
            #btnInstallCodex, #btnUninstallCodex,
            [data-cli-install], [data-cli-uninstall],
            #dlStripAgy, #dlStripClaude, #dlStripCodex,
            .settings-cmd-note {
              display: none !important;
            }
        """.trimIndent()
        return """
            (function(){
              try {
                var css = ${JSONObject.quote(earlyCss)};
                function mount() {
                  try {
                    var root = document.head || document.documentElement;
                    if (!root) return false;
                    var st = document.getElementById('m3-early-hide-win');
                    if (!st) {
                      st = document.createElement('style');
                      st.id = 'm3-early-hide-win';
                      root.appendChild(st);
                    }
                    st.textContent = css;
                    return true;
                  } catch (_) {
                    return false;
                  }
                }
                if (!mount()) {
                  document.addEventListener('DOMContentLoaded', mount, { once: true });
                }
              } catch (_) {}
            })();
        """.trimIndent()
    }

    fun buildExpressiveSkinJs(
        colorScheme: ColorScheme,
        isDark: Boolean,
        fontScale: Float = 1.0f,
        uiStyle: AndroidUiStyle = AndroidUiStyle.MATERIAL,
    ): String {
        val safeFontScale = fontScale.coerceIn(0.85f, 1.65f)
        val scaleStr = "%.3f".format(java.util.Locale.US, safeFontScale)
        val cardRadius = when (uiStyle) {
            AndroidUiStyle.MIUIX -> "18px"
            AndroidUiStyle.OLED -> "20px"
            AndroidUiStyle.MATERIAL -> "24px"
        }
        val cardBorder = when (uiStyle) {
            AndroidUiStyle.OLED -> "1px solid ${colorScheme.outlineVariant.hex()}"
            AndroidUiStyle.MIUIX -> "1px solid ${colorScheme.outlineVariant.hex()}"
            AndroidUiStyle.MATERIAL -> "transparent"
        }
        val bgHex = when (uiStyle) {
            AndroidUiStyle.OLED -> "#000000"
            AndroidUiStyle.MIUIX -> colorScheme.background.hex()
            AndroidUiStyle.MATERIAL -> colorScheme.surfaceContainerLow.hex()
        }
        val css = """
            :root, :root[data-theme="dark"], :root[data-theme="light"] {
              --m3-fs: $scaleStr;
              --bg: $bgHex !important;
              --header-bg: $bgHex !important;
              --card: ${colorScheme.surfaceContainer.hex()} !important;
              --modal-bg: ${colorScheme.surfaceContainerHigh.hex()} !important;
              --flyout-bg: ${colorScheme.surfaceContainerHigh.hex()} !important;
              --input-bg: ${colorScheme.surfaceContainerHighest.hex()} !important;
              --log-bg: ${colorScheme.surface.hex()} !important;
              --border: ${colorScheme.outlineVariant.hex()} !important;
              --card-border: $cardBorder !important;
              --card-highlight: none !important;
              --text: ${colorScheme.onSurface.hex()} !important;
              --muted: ${colorScheme.onSurfaceVariant.hex()} !important;
              --primary: ${colorScheme.primary.hex()} !important;
              --primary-hover: ${colorScheme.primary.hex()} !important;
              --text-accent: ${colorScheme.primary.hex()} !important;
              --on-primary: ${colorScheme.onPrimary.hex()} !important;
              --primary-rgb: ${colorScheme.primary.rgbCsv()} !important;
              --btn-bg: ${colorScheme.secondaryContainer.hex()} !important;
              --btn-hover: ${colorScheme.surfaceContainerHighest.hex()} !important;
              --danger: ${colorScheme.error.hex()} !important;
              --radius: $cardRadius !important;

              /* Google Material 3 Expressive Motion Tokens (replacing Windows 11 Fluent motion) */
              --ease-decelerate: cubic-bezier(0.05, 0.7, 0.1, 1.0) !important;   /* M3 Emphasized Decelerate */
              --ease-accelerate: cubic-bezier(0.3, 0.0, 0.8, 0.15) !important;   /* M3 Emphasized Accelerate */
              --ease-collapse: cubic-bezier(0.2, 0.0, 0.0, 1.0) !important;      /* M3 Standard */
              --ease-point: cubic-bezier(0.34, 1.36, 0.64, 1.0) !important;      /* M3 Expressive Spring */
              --dur-micro: 100ms !important;
              --dur-fast: 200ms !important;
              --dur-normal: 300ms !important;
              --dur-collapse: 350ms !important;
              --dur-entrance: 320ms !important;
            }

            /* Hide Windows/desktop-only appearance/wallpaper/viewport cards on Android; reveal Android-exclusive style & exam cards */
            #appearanceCard, #wallpaperCard, #browserViewportCard, #aiSettingsSubViewHead {
              display: none !important;
            }
            #androidThemeCard, #examSettingsDivider, #androidExamPluginCard {
              display: block !important;
            }
            ${if (uiStyle == AndroidUiStyle.OLED || uiStyle == AndroidUiStyle.MIUIX) """
            .card, .ai-card {
              border: 1px solid ${colorScheme.outlineVariant.hex()} !important;
              box-shadow: none !important;
            }
            """ else ""}

            /* Replace Win11 keyframes with Material 3 Expressive Fade-Through & Spring Scale */
            @keyframes win11PageRefresh {
              from { opacity: 0; transform: scale(0.97); }
              to { opacity: 1; transform: scale(1); }
            }
            @keyframes win11CardEnter {
              from { opacity: 0; transform: scale(0.96) translateY(8px); }
              to { opacity: 1; transform: scale(1) translateY(0); }
            }
            @keyframes win11Reveal {
              from { opacity: 0; transform: scale(0.94); }
              to { opacity: 1; transform: scale(1); }
            }

            html, body {
              height: 100% !important;
              width: 100% !important;
              overflow: hidden !important;
              font-family: "Roboto", system-ui, -apple-system, sans-serif !important;
              font-size: calc(15px * var(--m3-fs, 1)) !important;
              line-height: 1.48 !important;
              background: ${colorScheme.surfaceContainerLow.hex()} !important;
              color: ${colorScheme.onSurface.hex()} !important;
              overscroll-behavior-y: contain !important;
              touch-action: pan-y !important;
              -webkit-text-size-adjust: 100% !important;
            }
            .app-shell {
              height: 100% !important;
              max-height: 100% !important;
              display: flex !important;
              flex-direction: column !important;
              overflow: hidden !important;
            }
            /* Hide Windows Fluent header, tab bar, and redundant URL bar */
            .app-header, .tab-bar, #mobileNavCard {
              display: none !important;
            }
            .tab-content {
              flex: 1 1 auto !important;
              min-height: 0 !important;
              overflow-y: auto !important;
              overflow-x: hidden !important;
              -webkit-overflow-scrolling: touch !important;
              overscroll-behavior-y: contain !important;
              touch-action: pan-y !important;
              padding: 12px 14px 40px !important;
            }
            /* Subtle M3 standard opacity fade for WebView-hosted tabs (Sign <-> Settings) without jarring card stagger */
            @keyframes neoM3TabFade {
              from { opacity: 0.01; }
              to { opacity: 1; }
            }
            .tab-panel.active {
              animation: neoM3TabFade 170ms cubic-bezier(0.05, 0.7, 0.1, 1.0) both !important;
            }
            .tab-panel.active > *:not(.subview-anim-enter):not(.subview-anim-back) {
              animation: none !important;
              animation-delay: 0ms !important;
            }
            @keyframes neoSubViewEnter {
              from { opacity: 0; transform: translateX(24px) scale(0.985); }
              to { opacity: 1; transform: translateX(0) scale(1); }
            }
            @keyframes neoSubViewBack {
              from { opacity: 0; transform: translateX(-18px); }
              to { opacity: 1; transform: translateX(0); }
            }
            .tab-panel.active > .subview-anim-enter {
              animation: neoSubViewEnter 260ms cubic-bezier(0.05, 0.7, 0.1, 1.0) both !important;
            }
            .tab-panel.active > .subview-anim-back {
              animation: neoSubViewBack 220ms cubic-bezier(0.05, 0.7, 0.1, 1.0) both !important;
            }
            .card {
              background: ${colorScheme.surfaceContainer.hex()} !important;
              border: none !important;
              border-radius: 24px !important;
              padding: 16px !important;
              box-shadow: none !important;
              transition: transform 220ms cubic-bezier(0.34, 1.36, 0.64, 1.0), background-color 200ms cubic-bezier(0.2, 0.0, 0.0, 1.0) !important;
            }
            /* Fix collapsible cards (.ai-card) on Android touchscreens:
               1) Restore padding:0 so header fills rounded card cleanly (no inner rectangular box)
               2) Remove sticky :hover/:focus light rectangle on the last-tapped collapsible card */
            .card.ai-card {
              padding: 0 !important;
              overflow: hidden !important;
            }
            .ai-card-header {
              padding: 14px 16px !important;
              background: transparent !important;
              border-radius: 24px !important;
              outline: none !important;
              box-shadow: none !important;
              -webkit-tap-highlight-color: transparent !important;
            }
            .ai-card-header:hover,
            .ai-card-header:focus {
              background: transparent !important;
              outline: none !important;
              box-shadow: none !important;
            }
            .ai-card-header:active {
              background: rgba(var(--primary-rgb), 0.08) !important;
            }
            .ai-card-body {
              padding: 0 16px !important;
            }
            .ai-card-body::before {
              height: 12px !important;
            }
            .ai-card-body::after {
              height: 16px !important;
            }
            .ai-card:not(.collapsed) .ai-card-body {
              pointer-events: auto !important;
            }
            input, textarea {
              -webkit-user-select: text !important;
              user-select: text !important;
              pointer-events: auto !important;
              touch-action: manipulation !important;
            }
            /* Android-only: hide unnecessary desktop CLI source selector, on-demand download & uninstall controls */
            #rowAgyCustomPath, #rowClaudeCustomPath, #rowCodexCustomPath,
            #btnInstallAgy, #btnUninstallAgy,
            #btnInstallClaude, #btnUninstallClaude,
            #btnInstallCodex, #btnUninstallCodex,
            [data-cli-install], [data-cli-uninstall],
            #dlStripAgy, #dlStripClaude, #dlStripCodex,
            .settings-cmd-note {
              display: none !important;
            }
            /* Keep :has() isolated so Chrome < 105 never discards the standard rule above */
            .form-row:has(#cfgAgySource),
            .form-row:has(#cfgClaudeSource),
            .form-row:has(#cfgCodexSource) {
              display: none !important;
            }
            /* Android-only: 2x2 footer buttons — [开启灵动岛][重新查看使用教程] / [检查更新][日志导出] */
            .neo-settings-footer-top,
            .settings-footer-row {
              display: flex !important;
              align-items: stretch !important;
              justify-content: stretch !important;
              gap: 10px !important;
              width: 100% !important;
              margin-top: 4px !important;
            }
            .neo-settings-footer-top {
              margin-top: 12px !important;
            }
            .neo-settings-footer-top > .btn,
            .settings-footer-row > .btn,
            #__neo_android_live_island_btn,
            #btnReplayOnboarding,
            #__neo_android_check_update_btn,
            #__neo_android_debug_log_btn {
              flex: 1 1 0 !important;
              width: 50% !important;
              min-width: 0 !important;
              min-height: 44px !important;
              display: inline-flex !important;
              align-items: center !important;
              justify-content: center !important;
              text-align: center !important;
              font-size: calc(14.5px * var(--m3-fs, 1)) !important;
              padding: 0 10px !important;
            }
            #__neo_android_live_island_btn {
              flex-direction: column !important;
              gap: 1px !important;
              line-height: 1.18 !important;
              padding: 5px 8px !important;
            }
            #btnShareApp,
            #btnAboutApp,
            .settings-footer-divider,
            .settings-footer-row-secondary {
              display: none !important;
            }
            .neo-settings-footer-divider {
              height: 1px !important;
              width: 100% !important;
              background: ${colorScheme.outlineVariant.hex()} !important;
              opacity: 0.55 !important;
              margin: 12px 0 10px !important;
            }
            .neo-settings-footer-share {
              display: flex !important;
              align-items: stretch !important;
              justify-content: stretch !important;
              gap: 10px !important;
              width: 100% !important;
              margin-top: 0 !important;
            }
            #__neo_android_share_app_btn,
            #__neo_android_about_app_btn {
              flex: 1 1 0 !important;
              width: 50% !important;
              min-width: 0 !important;
              min-height: 44px !important;
              display: inline-flex !important;
              align-items: center !important;
              justify-content: center !important;
              text-align: center !important;
              font-size: calc(14.5px * var(--m3-fs, 1)) !important;
              padding: 0 10px !important;
            }
            button.btn:disabled {
              opacity: 0.52 !important;
              filter: grayscale(0.4) !important;
              pointer-events: none !important;
            }
            /* Full-screen onboarding comfortable spacing on Android */
            .ob-overlay {
              background: ${colorScheme.surfaceContainerLow.hex()} !important;
            }
            .ob-shell {
              max-width: 600px !important;
              padding: 20px 18px 18px !important;
            }
            * {
              -webkit-tap-highlight-color: transparent !important;
              scrollbar-width: none !important;
              -ms-overflow-style: none !important;
            }
            button:focus,
            .btn:focus,
            a:focus,
            [tabindex]:focus {
              outline: none !important;
              outline-width: 0 !important;
            }
            *::-webkit-scrollbar {
              display: none !important;
              width: 0 !important;
              height: 0 !important;
            }

            /* ==================== Android Material 3 Dynamic Typography (follows system fontScale) ==================== */
            .card-title,
            .ai-card-title,
            .modal-header,
            .sign-activity-course,
            .sign-history-course-name,
            .sign-history-detail-title {
              font-size: calc(16px * var(--m3-fs, 1)) !important;
              font-weight: 600 !important;
              letter-spacing: 0.1px !important;
              line-height: 1.38 !important;
            }
            .section-divider {
              font-size: calc(14px * var(--m3-fs, 1)) !important;
              font-weight: 600 !important;
              padding: 6px 4px 2px !important;
            }
            .form-row > label,
            .form-col > label,
            .exam-timed-label {
              font-size: calc(14px * var(--m3-fs, 1)) !important;
              line-height: 1.35 !important;
            }
            .form-row > label {
              width: auto !important;
              min-width: calc(82px * var(--m3-fs, 1)) !important;
              max-width: 128px !important;
            }
            .check-row,
            .account-user,
            .sign-history-record-loc,
            .sign-alert-text,
            .auth-stage-text,
            .sign-loc-addon-title,
            .ob-feature-title,
            .ob-provider-name,
            .ob-loc-title,
            .ob-brand-mini {
              font-size: calc(14.5px * var(--m3-fs, 1)) !important;
              line-height: 1.45 !important;
            }
            .meta-line,
            .status-text,
            .hint,
            .account-empty,
            .account-remark,
            .ai-card-summary,
            .sign-activity-sub,
            .sign-history-course-meta,
            .sign-history-course-right,
            .sign-history-detail-sub,
            .sign-history-record-time,
            .sign-item-result,
            .gesture-divider,
            .gesture-seq-row,
            .ob-hero-sub,
            .ob-step-desc,
            .ob-feature-desc,
            .ob-soft-note,
            .ob-mini-label,
            .ob-provider-tagline,
            .ob-provider-count,
            .ob-loc-sub,
            .ob-outro-sub,
            .adv-details summary {
              font-size: calc(13.5px * var(--m3-fs, 1)) !important;
              line-height: 1.48 !important;
            }
            .ai-card-summary {
              max-width: 175px !important;
            }
            .acc-status-pill,
            .mode-pill,
            .account-tag,
            .ai-active-tag,
            .sign-type-pill,
            .sign-status-pill,
            .sign-history-latest-tag,
            .sign-history-record-type,
            .ob-step-pill,
            .ob-chip,
            .ob-provider-badge {
              font-size: calc(12.5px * var(--m3-fs, 1)) !important;
              padding: 3px 10px !important;
              line-height: 1.3 !important;
            }
            .stopwatch-stage {
              font-size: calc(14px * var(--m3-fs, 1)) !important;
            }
            .stopwatch-clock {
              font-size: calc(16px * var(--m3-fs, 1)) !important;
            }
            .ob-hero-title {
              font-size: calc(22px * var(--m3-fs, 1)) !important;
              line-height: 1.3 !important;
            }
            .ob-outro-title {
              font-size: calc(21px * var(--m3-fs, 1)) !important;
              line-height: 1.3 !important;
            }
            .ob-step-title {
              font-size: calc(19px * var(--m3-fs, 1)) !important;
              line-height: 1.35 !important;
            }
            .sign-code-single {
              font-size: calc(22px * var(--m3-fs, 1)) !important;
            }
            .toast {
              font-size: calc(14px * var(--m3-fs, 1)) !important;
              padding: 10px 16px !important;
            }
            .btn {
              min-height: 44px !important;
              border-radius: 999px !important;
              border: none !important;
              background: ${colorScheme.secondaryContainer.hex()} !important;
              color: ${colorScheme.onSecondaryContainer.hex()} !important;
              font-size: calc(14.5px * var(--m3-fs, 1)) !important;
              font-weight: 600 !important;
              padding: 8px 16px !important;
              transition: transform 180ms cubic-bezier(0.34, 1.36, 0.64, 1.0), opacity 160ms ease !important;
            }
            .btn:active:not(:disabled) {
              transform: scale(0.96) !important;
              border-radius: 16px !important;
            }
            .btn-lg {
              min-height: 50px !important;
              height: auto !important;
              font-size: calc(15.5px * var(--m3-fs, 1)) !important;
              line-height: 1.35 !important;
              white-space: normal !important;
              text-align: center !important;
              padding: 11px 16px !important;
              border-radius: 999px !important;
            }
            .tab-panel {
              gap: 12px !important;
              min-height: auto !important;
            }
            .card {
              flex-shrink: 0 !important;
            }
            .action-stack {
              gap: 10px !important;
            }
            .mode-banner {
              padding: 10px 12px !important;
              gap: 10px !important;
            }
            .exam-timed-box {
              padding: 12px 14px !important;
              gap: 10px !important;
              margin-top: 2px !important;
              overflow: hidden !important;
            }
            .exam-timed-box .check-row {
              align-items: flex-start !important;
            }
            .exam-timed-row {
              padding-left: 0 !important;
              gap: 8px !important;
              row-gap: 8px !important;
            }
            .exam-timed-row .btn-xs {
              min-height: 34px !important;
              padding: 4px 12px !important;
            }
            .neo-plugin-row {
              display: grid !important;
              grid-template-columns: repeat(2, 1fr) !important;
              gap: 6px !important;
              margin-top: 2px !important;
            }
            .neo-plugin-progress {
              display: flex !important;
              flex-direction: column !important;
              gap: 4px !important;
              padding: 8px 12px !important;
              border-radius: 16px !important;
              background: ${colorScheme.surfaceContainerHigh.hex()} !important;
            }
            .neo-plugin-progress.hidden {
              display: none !important;
            }
            .neo-plugin-msg {
              font-size: calc(13px * var(--m3-fs, 1)) !important;
              color: ${colorScheme.onSurfaceVariant.hex()} !important;
              line-height: 1.4 !important;
              word-break: break-word !important;
            }
            /* Android-only: in-app update download records below settings footer buttons */
            #androidUpdateDownloadsBox {
              display: flex;
              flex-direction: column;
              gap: 10px;
              margin-top: 12px;
              padding: 14px;
              border-radius: 24px;
              background: ${colorScheme.surfaceContainer.hex()} !important;
              color: ${colorScheme.onSurface.hex()} !important;
              box-sizing: border-box;
            }
            #androidUpdateDownloadsBox.android-update-downloads-hidden {
              display: none !important;
            }
            .android-update-dl-titlebar {
              display: flex;
              align-items: center;
              justify-content: space-between;
              gap: 10px;
              min-width: 0;
            }
            .android-update-dl-title {
              flex: 1 1 auto;
              min-width: 0;
              font-size: calc(15px * var(--m3-fs, 1));
              font-weight: 600;
              color: ${colorScheme.onSurface.hex()};
              line-height: 1.35;
            }
            .android-update-dl-speed {
              flex: 0 0 auto;
              display: none;
              font-size: calc(12.5px * var(--m3-fs, 1));
              font-weight: 600;
              color: ${colorScheme.primary.hex()};
              white-space: nowrap;
            }
            .android-update-dl-speed.is-active {
              display: inline-block;
            }
            .android-update-dl-item {
              display: flex;
              align-items: center;
              gap: 10px;
              padding: 10px 12px;
              border-radius: 18px;
              background: ${colorScheme.surfaceContainerHigh.hex()} !important;
              box-sizing: border-box;
            }
            .android-update-dl-main {
              flex: 1 1 auto;
              min-width: 0;
            }
            .android-update-dl-head {
              display: flex;
              align-items: center;
              justify-content: space-between;
              gap: 8px;
            }
            .android-update-dl-name-wrap {
              display: flex;
              align-items: baseline;
              gap: 6px;
              flex: 1 1 auto;
              min-width: 0;
            }
            .android-update-dl-name {
              font-size: calc(14px * var(--m3-fs, 1));
              font-weight: 600;
              color: ${colorScheme.onSurface.hex()};
              overflow: hidden;
              text-overflow: ellipsis;
              white-space: nowrap;
            }
            .android-update-dl-version {
              flex: 0 0 auto;
              font-size: calc(12.5px * var(--m3-fs, 1));
              color: ${colorScheme.onSurfaceVariant.hex()};
              white-space: nowrap;
            }
            .android-update-dl-pct {
              flex: 0 0 auto;
              font-size: calc(12.5px * var(--m3-fs, 1));
              color: ${colorScheme.onSurfaceVariant.hex()};
              white-space: nowrap;
            }
            .android-update-dl-track {
              height: 7px;
              margin-top: 7px;
              border-radius: 999px;
              background: ${colorScheme.surfaceContainerHighest.hex()};
              overflow: hidden;
            }
            .android-update-dl-bar {
              height: 100%;
              border-radius: 999px;
              background: ${colorScheme.primary.hex()};
              transition: width 220ms cubic-bezier(0.2, 0.0, 0.0, 1.0);
            }
            .android-update-dl-bar.is-failed {
              background: ${colorScheme.error.hex()};
            }
            .android-update-dl-bar.is-paused {
              background: ${colorScheme.outline.hex()};
              opacity: 0.6;
            }
            .android-update-dl-error {
              margin-top: 5px;
              font-size: calc(12px * var(--m3-fs, 1));
              line-height: 1.4;
              color: ${colorScheme.error.hex()};
              word-break: break-word;
            }
            .android-update-dl-actions {
              flex: 0 0 auto;
              display: flex;
              align-items: center;
              gap: 6px;
            }
            #androidUpdateDownloadsBox .android-update-dl-btn {
              flex: 0 0 auto;
              min-width: 0;
              min-height: 36px !important;
              padding: 5px 11px !important;
              font-size: calc(13px * var(--m3-fs, 1)) !important;
              white-space: nowrap;
            }
            #androidUpdateDownloadsBox .android-update-dl-btn-delete {
              background: transparent !important;
              color: ${colorScheme.error.hex()} !important;
              border: 1px solid ${colorScheme.outlineVariant.hex()} !important;
            }
            @keyframes androidDlOverlayEnter {
              from { opacity: 0; }
              to { opacity: 1; }
            }
            .android-update-dl-confirm-overlay {
              position: fixed;
              top: 0;
              right: 0;
              bottom: 0;
              left: 0;
              z-index: 9999;
              display: flex;
              align-items: center;
              justify-content: center;
              padding: 24px;
              background: rgba(0, 0, 0, 0.42);
              backdrop-filter: blur(10px);
              -webkit-backdrop-filter: blur(10px);
              box-sizing: border-box;
              animation: androidDlOverlayEnter var(--dur-fast, 167ms) var(--ease-decelerate, cubic-bezier(0.05, 0.7, 0.1, 1.0)) both;
            }
            .android-update-dl-confirm-overlay.modal-closing {
              opacity: 0;
              pointer-events: none;
              animation: none;
              transition: opacity var(--dur-fast, 167ms) var(--ease-accelerate, cubic-bezier(0.3, 0.0, 0.8, 0.15));
            }
            .android-update-dl-confirm-card {
              width: 100%;
              max-width: 340px;
              display: flex;
              flex-direction: column;
              gap: 10px;
              padding: 20px 18px 16px;
              border-radius: 24px;
              background: ${colorScheme.surfaceContainerHigh.hex()} !important;
              color: ${colorScheme.onSurface.hex()} !important;
              box-shadow: 0 16px 40px rgba(0, 0, 0, 0.28);
              box-sizing: border-box;
              animation: win11DialogEnter var(--dur-normal, 250ms) var(--ease-decelerate, cubic-bezier(0.05, 0.7, 0.1, 1.0)) both;
            }
            .android-update-dl-confirm-overlay.modal-closing .android-update-dl-confirm-card {
              animation: win11DialogExit var(--dur-fast, 167ms) var(--ease-accelerate, cubic-bezier(0.3, 0.0, 0.8, 0.15)) both;
            }
            @media (prefers-reduced-motion: reduce) {
              .android-update-dl-confirm-overlay,
              .android-update-dl-confirm-overlay .android-update-dl-confirm-card {
                animation: none !important;
                transition: none !important;
              }
            }
            html.reduce-motion .android-update-dl-confirm-overlay,
            html.reduce-motion .android-update-dl-confirm-overlay .android-update-dl-confirm-card,
            :root[data-motion="reduced"] .android-update-dl-confirm-overlay,
            :root[data-motion="reduced"] .android-update-dl-confirm-overlay .android-update-dl-confirm-card {
              animation: none !important;
              transition: none !important;
            }
            .android-update-dl-confirm-title {
              font-size: calc(17px * var(--m3-fs, 1));
              font-weight: 600;
              line-height: 1.35;
              color: ${colorScheme.onSurface.hex()};
            }
            .android-update-dl-confirm-desc {
              font-size: calc(14px * var(--m3-fs, 1));
              line-height: 1.5;
              color: ${colorScheme.onSurfaceVariant.hex()};
              word-break: break-word;
            }
            .android-update-dl-confirm-actions {
              display: flex;
              justify-content: flex-end;
              gap: 8px;
              margin-top: 6px;
            }
            #__neo_android_dl_confirm_overlay .android-update-dl-confirm-btn {
              flex: 0 0 auto;
              min-width: 82px;
              min-height: 40px !important;
              padding: 6px 14px !important;
              font-size: calc(14px * var(--m3-fs, 1)) !important;
            }
            .btn-primary {
              background: ${colorScheme.primary.hex()} !important;
              color: ${colorScheme.onPrimary.hex()} !important;
            }
            .btn-success {
              background: ${colorScheme.tertiaryContainer.hex()} !important;
              color: ${colorScheme.onTertiaryContainer.hex()} !important;
            }
            .btn-danger {
              background: ${colorScheme.errorContainer.hex()} !important;
              color: ${colorScheme.onErrorContainer.hex()} !important;
            }
            .btn-xs, .btn-sm {
              min-height: 38px !important;
              font-size: calc(14px * var(--m3-fs, 1)) !important;
              padding: 6px 14px !important;
            }
            .input, .fluent-select-trigger {
              min-height: 46px !important;
              border-radius: 16px !important;
              border: 1px solid ${colorScheme.outlineVariant.hex()} !important;
              background: ${colorScheme.surfaceContainerHighest.hex()} !important;
              color: ${colorScheme.onSurface.hex()} !important;
              font-size: calc(15px * var(--m3-fs, 1)) !important;
              padding: 10px 14px !important;
              transition: border-color 200ms cubic-bezier(0.2, 0.0, 0.0, 1.0), box-shadow 200ms cubic-bezier(0.2, 0.0, 0.0, 1.0) !important;
            }
            .pwd-input-wrap > .input.pwd-input-field {
              padding-right: 44px !important;
            }
            .pwd-eye-btn {
              right: 6px !important;
              width: 34px !important;
              height: 34px !important;
              color: ${colorScheme.onSurfaceVariant.hex()} !important;
            }
            .input.exam-min-input {
              width: 72px !important;
              flex: 0 0 72px !important;
              min-height: 36px !important;
              padding: 5px 8px !important;
              text-align: center !important;
            }
            .fluent-option {
              font-size: calc(15px * var(--m3-fs, 1)) !important;
              padding: 11px 14px !important;
            }
            .mode-banner, .stopwatch-box, .account-item, .sign-activity-item, .exam-timed-box, .sign-history-course, .sign-history-record {
              border-radius: 20px !important;
              border: none !important;
              background: ${colorScheme.surfaceContainerHigh.hex()} !important;
            }
            .sign-history-course.is-latest {
              background: rgba(46, 125, 50, 0.16) !important;
              border: 1px solid rgba(46, 125, 50, 0.45) !important;
            }
            .sign-history-course:hover,
            .sign-history-course:focus {
              outline: none !important;
              box-shadow: none !important;
            }
            .log-box, .output-box {
              border-radius: 18px !important;
              border: 1px solid ${colorScheme.outlineVariant.hex()} !important;
              background: ${colorScheme.surface.hex()} !important;
              font-size: calc(13px * var(--m3-fs, 1)) !important;
              line-height: 1.55 !important;
              -webkit-overflow-scrolling: touch !important;
              touch-action: pan-y !important;
            }
            .sign-support-tag {
              font-size: calc(13px * var(--m3-fs, 1)) !important;
              padding: 4px 10px !important;
            }
            .sign-guide-modal-card .modal-header {
              font-size: calc(17px * var(--m3-fs, 1)) !important;
              padding: 14px 16px !important;
            }
            .sign-guide-name {
              font-size: calc(16px * var(--m3-fs, 1)) !important;
            }
            .sign-guide-badge {
              font-size: calc(12.5px * var(--m3-fs, 1)) !important;
              padding: 2px 9px !important;
            }
            .sign-guide-desc,
            .sign-guide-bullets {
              font-size: calc(14.5px * var(--m3-fs, 1)) !important;
              line-height: 1.65 !important;
            }
            .sign-guide-item {
              border-radius: 16px !important;
              padding: 12px 14px !important;
            }
            .modal-card {
              border-radius: 28px !important;
              border: none !important;
              background: ${colorScheme.surfaceContainerHigh.hex()} !important;
            }
            #modalAboutApp.modal {
              padding: 14px !important;
            }
            #modalAboutApp .about-modal-card {
              width: 100% !important;
              max-width: none !important;
            }
            #modalAboutApp .about-link-item {
              min-height: 44px !important;
              border-radius: 16px !important;
            }
            .fluent-flyout {
              border-radius: 20px !important;
              background: ${colorScheme.surfaceContainerHighest.hex()} !important;
              border: 1px solid ${colorScheme.outlineVariant.hex()} !important;
              animation: win11Reveal 220ms cubic-bezier(0.05, 0.7, 0.1, 1.0) both !important;
            }
            * {
              corner-shape: round !important;
            }
            /* Legacy Android WebView (Chrome < 84) flexbox gap polyfill — ZERO effect on modern phones! */
            html.legacy-no-flex-gap .tab-panel > * + * {
              margin-top: 12px !important;
            }
            html.legacy-no-flex-gap .card > * + *,
            html.legacy-no-flex-gap .ai-card-body > * + *,
            html.legacy-no-flex-gap .form-col > * + *,
            html.legacy-no-flex-gap .account-list > * + *,
            html.legacy-no-flex-gap .sign-activity-list > * + *,
            html.legacy-no-flex-gap .sign-history-list > * + *,
            html.legacy-no-flex-gap .modal-body > * + * {
              margin-top: 10px !important;
            }
            html.legacy-no-flex-gap .ai-card-body::before,
            html.legacy-no-flex-gap .ai-card-body::after {
              margin-top: 0 !important;
              margin-bottom: 0 !important;
            }
            html.legacy-no-flex-gap .form-row > * + *,
            html.legacy-no-flex-gap .inline-row > * + *,
            html.legacy-no-flex-gap .btn-row > * + *,
            html.legacy-no-flex-gap .neo-settings-footer-top > * + *,
            html.legacy-no-flex-gap .settings-footer-row > * + *,
            html.legacy-no-flex-gap .card-title-row > * + *,
            html.legacy-no-flex-gap .mode-banner > * + *,
            html.legacy-no-flex-gap .ai-card-right > * + * {
              margin-left: 10px !important;
            }
            html.legacy-no-flex-gap .settings-footer-row {
              margin-top: 14px !important;
            }
            /* Compact-width phones (<= 380dp, e.g. 1080p@3x iQOO/Redmi): match flagship 411dp visual proportion */
            @media (max-width: 380px) {
              :root, :root[data-theme="dark"], :root[data-theme="light"] {
                --m3-fs: calc($scaleStr * 0.92);
              }
              .tab-content {
                padding: 10px 12px 36px !important;
              }
              .card {
                padding: 14px !important;
                border-radius: 20px !important;
              }
              .ai-card-header {
                padding: 12px 14px !important;
              }
              .ai-card-body {
                padding: 0 14px !important;
              }
              .ai-card-body::before {
                height: 10px !important;
              }
              .ai-card-body::after {
                height: 14px !important;
              }
              .form-row > label {
                min-width: calc(70px * var(--m3-fs, 1)) !important;
                max-width: 104px !important;
              }
              .ai-card-summary {
                max-width: 140px !important;
              }
              .ob-shell {
                padding: 16px 14px 14px !important;
              }
              .ob-footer .btn {
                padding-left: 12px !important;
                padding-right: 12px !important;
              }
              .android-update-dl-item {
                gap: 8px !important;
                padding: 9px 10px !important;
              }
              .android-update-dl-actions {
                gap: 4px !important;
              }
              #androidUpdateDownloadsBox .android-update-dl-btn {
                min-height: 34px !important;
                padding: 5px 9px !important;
                font-size: calc(12.5px * var(--m3-fs, 1)) !important;
              }
            }
        """.trimIndent()

        val themeMode = if (isDark) "dark" else "light"
        return """
            (function(){
              try {
                document.documentElement.dataset.theme = '$themeMode';
                document.documentElement.dataset.mica = 'off';
                // Runtime flexbox gap feature detection (only activates polyfill on Chrome < 84 WebView)
                try {
                  var _fg = document.createElement('div');
                  _fg.style.cssText = 'display:flex;flex-direction:column;row-gap:1px;position:absolute;visibility:hidden;pointer-events:none;';
                  _fg.appendChild(document.createElement('div'));
                  _fg.appendChild(document.createElement('div'));
                  if (document.body) {
                    document.body.appendChild(_fg);
                    var _hasFlexGap = (_fg.scrollHeight === 1);
                    _fg.parentNode.removeChild(_fg);
                    document.documentElement.classList.toggle('legacy-no-flex-gap', !_hasFlexGap);
                  }
                } catch(_) {}
                var st = document.getElementById('m3-expressive-skin');
                if (!st) {
                  st = document.createElement('style');
                  st.id = 'm3-expressive-skin';
                  (document.head || document.documentElement).appendChild(st);
                }
                st.textContent = ${JSONObject.quote(css)};
                window.__neoM3SkinInjected = true;

                // Android-only enhancement: inject manual OAuth authorization code input + smart paste/auto-submit into #authFlowBox
                // (uses existing POST /api/cli/auth/stdin without touching shared web/index.html)
                var modalAuthEl = document.getElementById('modalAuth');
                var authFlowBoxEl = document.getElementById('authFlowBox');
                var modalBody = authFlowBoxEl || document.querySelector('#modalAuth .modal-body');
                if (modalBody && !document.getElementById('__neo_android_auth_code_box')) {
                  var box = document.createElement('div');
                  box.id = '__neo_android_auth_code_box';
                  box.style.cssText = 'margin-top:12px;padding:12px;border-radius:18px;background:var(--card);display:flex;flex-direction:column;gap:8px;';

                  var lbl = document.createElement('div');
                  lbl.textContent = '授权代码';
                  lbl.style.cssText = 'font-size:calc(13px * var(--m3-fs, 1));color:var(--muted);line-height:1.45;';

                  var row = document.createElement('div');
                  row.style.cssText = 'display:flex;gap:8px;align-items:center;';

                  var inp = document.createElement('input');
                  inp.id = '__neo_android_auth_code_input';
                  inp.className = 'input';
                  inp.type = 'text';
                  inp.autocomplete = 'off';
                  inp.placeholder = '粘贴授权码...';
                  inp.style.cssText = 'flex:1;min-width:0;';

                  var btn = document.createElement('button');
                  btn.id = '__neo_android_auth_code_btn';
                  btn.type = 'button';
                  btn.className = 'btn btn-primary btn-sm';
                  btn.textContent = '粘贴并提交代码';
                  btn.style.cssText = 'flex-shrink:0;';

                  var tip = document.createElement('div');
                  tip.id = '__neo_android_auth_code_tip';
                  tip.style.cssText = 'font-size:calc(13px * var(--m3-fs, 1));color:var(--text-accent);display:none;';

                  var authSubmitting = false;
                  var preAuthClipSnapshot = '';
                  var lastAutoSubmittedClip = '';
                  var lastGlobalSubmittedClip = '';

                  function syncAuthBtnLabel() {
                    if (authSubmitting) return;
                    var hasText = (inp.value || '').trim().length > 0;
                    btn.textContent = hasText ? '提交代码' : '粘贴并提交代码';
                  }

                  async function readAndroidClipboard() {
                    try {
                      if (window.AndroidAuthClipboardBridge && window.AndroidAuthClipboardBridge.readClipboardText) {
                        var nativeTxt = window.AndroidAuthClipboardBridge.readClipboardText();
                        if (typeof nativeTxt === 'string') return nativeTxt.trim();
                      }
                    } catch (_) {}
                    try {
                      if (navigator.clipboard && navigator.clipboard.readText) {
                        var webTxt = await navigator.clipboard.readText();
                        if (typeof webTxt === 'string') return webTxt.trim();
                      }
                    } catch (_) {}
                    return '';
                  }

                  function looksLikeOAuthPayload(text, changedSinceOpen) {
                    if (!text || text.length < 10 || text.length > 2048) return false;
                    if (/[\r\n]/.test(text)) return false;
                    var low = text.toLowerCase();
                    if ((low.indexOf('http://localhost:') === 0 || low.indexOf('http://127.0.0.1:') === 0) &&
                        (low.indexOf('code=') !== -1 || low.indexOf('state=') !== -1 || low.indexOf('callback') !== -1 || low.indexOf('oauth') !== -1)) {
                      return true;
                    }
                    // Only accept known provider codes when newly copied or matching current provider
                    var curTitle = (document.getElementById('authTitle') && document.getElementById('authTitle').textContent || '').toLowerCase();
                    // Google OAuth manual code (4/0A... or 4/...)
                    if (/^4\/[A-Za-z0-9._~\/+=-]{16,}$/.test(text)) {
                      return changedSinceOpen || curTitle.indexOf('agy') !== -1;
                    }
                    // Claude Code manual auth code (<code>#<state>)
                    if (/^[A-Za-z0-9._~\/+=-]{12,}#[A-Za-z0-9._~\/+=-]{8,}$/.test(text)) {
                      return changedSinceOpen || curTitle.indexOf('claude') !== -1;
                    }
                    // Newly copied single-line OAuth code / token after browser launch
                    if (changedSinceOpen && /^[A-Za-z0-9._~:/?#\[\]@!$&'()*+,;=%-]{16,600}$/.test(text) && !/^https?:\/\/(?!localhost|127\.0\.0\.1)/i.test(text)) {
                      return true;
                    }
                    return false;
                  }

                  async function submitAuthCode(overrideVal, isAuto) {
                    if (authSubmitting) return;
                    var val = (overrideVal !== undefined && overrideVal !== null ? String(overrideVal) : (inp.value || '')).trim();
                    if (!val) {
                      var clip = await readAndroidClipboard();
                      if (!clip) {
                        tip.style.display = 'block';
                        tip.textContent = '剪贴板为空，请先复制浏览器中的授权码或回调链接';
                        return;
                      }
                      inp.value = clip;
                      val = clip;
                    }
                    authSubmitting = true;
                    btn.disabled = true;
                    btn.textContent = '提交中...';
                    if (isAuto) {
                      tip.style.display = 'block';
                      tip.textContent = '已自动识别剪贴板授权码，正在提交...';
                    }
                    try {
                      var res = await fetch('/api/cli/auth/stdin', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({ text: val })
                      });
                      var data = await res.json();
                      tip.style.display = 'block';
                      tip.textContent = data.message || (data.ok ? '已提交，等待授权生效...' : '提交失败');
                      if (data.ok) {
                        lastAutoSubmittedClip = val;
                        lastGlobalSubmittedClip = val;
                        inp.value = '';
                      }
                    } catch (err) {
                      tip.style.display = 'block';
                      tip.textContent = '发送失败：' + (err && err.message ? err.message : err);
                    } finally {
                      authSubmitting = false;
                      btn.disabled = false;
                      syncAuthBtnLabel();
                    }
                  }

                  function isAuthFlowVisible() {
                    if (!modalAuthEl || modalAuthEl.classList.contains('hidden')) return false;
                    if (authFlowBoxEl && authFlowBoxEl.classList.contains('hidden')) return false;
                    return true;
                  }

                  window.__neoAndroidCheckAuthClipboard = async function() {
                    try {
                      if (!isAuthFlowVisible()) return;
                      if (authSubmitting) return;
                      if ((inp.value || '').trim().length > 0) return;
                      var clip = await readAndroidClipboard();
                      if (!clip || clip === lastAutoSubmittedClip || clip === lastGlobalSubmittedClip) return;
                      var changed = clip !== preAuthClipSnapshot;
                      if (!looksLikeOAuthPayload(clip, changed)) return;
                      inp.value = clip;
                      syncAuthBtnLabel();
                      await submitAuthCode(clip, true);
                    } catch (_) {}
                  };

                  if (modalAuthEl && typeof MutationObserver !== 'undefined') {
                    var wasFlowVisible = isAuthFlowVisible();
                    var onAuthVisChange = function() {
                      var nowFlowVisible = isAuthFlowVisible();
                      if (!wasFlowVisible && nowFlowVisible) {
                        inp.value = '';
                        tip.style.display = 'none';
                        lastAutoSubmittedClip = '';
                        syncAuthBtnLabel();
                        readAndroidClipboard().then(function(c) { preAuthClipSnapshot = c || ''; });
                      }
                      wasFlowVisible = nowFlowVisible;
                    };
                    var authVisObs = new MutationObserver(onAuthVisChange);
                    authVisObs.observe(modalAuthEl, { attributes: true, attributeFilter: ['class'] });
                    if (authFlowBoxEl) {
                      authVisObs.observe(authFlowBoxEl, { attributes: true, attributeFilter: ['class'] });
                    }
                  }

                  inp.addEventListener('input', syncAuthBtnLabel);
                  inp.addEventListener('change', syncAuthBtnLabel);
                  inp.addEventListener('paste', function() { setTimeout(syncAuthBtnLabel, 20); });
                  inp.addEventListener('cut', function() { setTimeout(syncAuthBtnLabel, 20); });
                  btn.addEventListener('click', function() { submitAuthCode(null, false); });
                  inp.addEventListener('keydown', function(ev) {
                    if (ev.key === 'Enter') { ev.preventDefault(); submitAuthCode(null, false); }
                  });
                  syncAuthBtnLabel();

                  row.appendChild(inp);
                  row.appendChild(btn);
                  box.appendChild(lbl);
                  box.appendChild(row);
                  box.appendChild(tip);

                  var detailsEl = modalBody.querySelector('details');
                  if (detailsEl) {
                    modalBody.insertBefore(box, detailsEl);
                  } else {
                    modalBody.appendChild(box);
                  }
                }

                // Android-only: inject "下载插件 / 卸载插件" row under each CLI AI card (agy / claude / codex)
                var cliPluginCards = [
                  { target: 'agy', cardId: 'aiCardAgy' },
                  { target: 'claude', cardId: 'aiCardClaude' },
                  { target: 'codex', cardId: 'aiCardCodex' }
                ];
                cliPluginCards.forEach(function(item) {
                  var cardEl = document.getElementById(item.cardId);
                  var btnGrid = cardEl ? cardEl.querySelector('.btn-grid') : null;
                  if (btnGrid && !document.getElementById('__neo_plugin_row_' + item.target)) {
                    var pRow = document.createElement('div');
                    pRow.id = '__neo_plugin_row_' + item.target;
                    pRow.className = 'neo-plugin-row';

                    var dlBtn = document.createElement('button');
                    dlBtn.type = 'button';
                    dlBtn.id = '__neo_plugin_dl_' + item.target;
                    dlBtn.className = 'btn btn-sm';
                    dlBtn.textContent = '下载插件';
                    dlBtn.addEventListener('click', function() {
                      var mode = dlBtn.getAttribute('data-action-mode') || 'download';
                      if (mode === 'check-update') {
                        if (window.AndroidCliPluginBridge && window.AndroidCliPluginBridge.checkPluginUpdate) {
                          window.AndroidCliPluginBridge.checkPluginUpdate(item.target);
                        }
                      } else if (window.AndroidCliPluginBridge && window.AndroidCliPluginBridge.downloadPlugin) {
                        window.AndroidCliPluginBridge.downloadPlugin(item.target);
                      }
                    });

                    var unBtn = document.createElement('button');
                    unBtn.type = 'button';
                    unBtn.id = '__neo_plugin_un_' + item.target;
                    unBtn.className = 'btn btn-sm';
                    unBtn.textContent = '卸载插件';
                    unBtn.disabled = true;
                    unBtn.addEventListener('click', function() {
                      if (window.AndroidCliPluginBridge && window.AndroidCliPluginBridge.uninstallPlugin) {
                        window.AndroidCliPluginBridge.uninstallPlugin(item.target);
                      }
                    });

                    pRow.appendChild(dlBtn);
                    pRow.appendChild(unBtn);

                    var progBox = document.createElement('div');
                    progBox.id = '__neo_plugin_prog_' + item.target;
                    progBox.className = 'neo-plugin-progress hidden';

                    var progMsg = document.createElement('div');
                    progMsg.id = '__neo_plugin_msg_' + item.target;
                    progMsg.className = 'neo-plugin-msg';

                    var progTrack = document.createElement('div');
                    progTrack.className = 'progress-track';
                    var progBar = document.createElement('div');
                    progBar.id = '__neo_plugin_bar_' + item.target;
                    progBar.className = 'progress-bar';
                    progBar.style.width = '0%';
                    progTrack.appendChild(progBar);

                    progBox.appendChild(progMsg);
                    progBox.appendChild(progTrack);

                    btnGrid.insertAdjacentElement('afterend', pRow);
                    pRow.insertAdjacentElement('afterend', progBox);
                  }
                });

                window.__neoAndroidRefreshPlugins = function(rawJson) {
                  try {
                    var parsed = typeof rawJson === 'string' ? JSON.parse(rawJson) : rawJson;
                    if (!parsed || typeof parsed !== 'object') return;
                    ['agy', 'claude', 'codex'].forEach(function(t) {
                      var st = parsed[t];
                      if (!st) return;
                      var dlBtn = document.getElementById('__neo_plugin_dl_' + t);
                      var unBtn = document.getElementById('__neo_plugin_un_' + t);
                      var progBox = document.getElementById('__neo_plugin_prog_' + t);
                      var progMsg = document.getElementById('__neo_plugin_msg_' + t);
                      var progBar = document.getElementById('__neo_plugin_bar_' + t);
                      if (dlBtn) {
                        var busy = !!st.downloading || !!st.checkingUpdate;
                        dlBtn.disabled = busy;
                        if (st.downloading) {
                          dlBtn.setAttribute('data-action-mode', 'download');
                          dlBtn.className = 'btn btn-sm';
                          dlBtn.textContent = st.installed ? '更新中...' : '下载中...';
                        } else if (st.checkingUpdate) {
                          dlBtn.setAttribute('data-action-mode', 'check-update');
                          dlBtn.className = 'btn btn-sm';
                          dlBtn.textContent = '检查中...';
                        } else if (st.installed && st.updateAvailable) {
                          dlBtn.setAttribute('data-action-mode', 'update');
                          dlBtn.className = 'btn btn-sm btn-primary';
                          dlBtn.textContent = '立即更新';
                        } else if (st.installed) {
                          dlBtn.setAttribute('data-action-mode', 'check-update');
                          dlBtn.className = 'btn btn-sm';
                          dlBtn.textContent = '检查更新';
                        } else {
                          dlBtn.setAttribute('data-action-mode', 'download');
                          dlBtn.className = 'btn btn-sm';
                          dlBtn.textContent = '下载插件';
                        }
                      }
                      if (unBtn) {
                        unBtn.disabled = !st.installed || !!st.downloading || !!st.checkingUpdate;
                      }
                      if (progBox && progMsg && progBar) {
                        var showProg = !!st.downloading;
                        if (showProg) {
                          progBox.classList.remove('hidden');
                          progMsg.textContent = st.message || '正在下载插件...';
                          var pct = typeof st.percent === 'number' && st.percent >= 0 ? Math.min(100, st.percent) : 35;
                          progBar.style.width = pct + '%';
                        } else {
                          progBox.classList.add('hidden');
                        }
                      }
                    });
                  } catch (_) {}
                };

                try {
                  if (window.AndroidCliPluginBridge && window.AndroidCliPluginBridge.getPluginStatusesJson) {
                    window.__neoAndroidRefreshPlugins(window.AndroidCliPluginBridge.getPluginStatusesJson());
                  }
                } catch (_) {}

                // Android-only: 2x2 footer buttons in 账号与 AI 设置
                // Row 1: [ 开启灵动岛 ] [ 重新查看使用教程 ]
                // Row 2: [ 检查更新 ] [ 日志导出 ]
                var footerRow = document.querySelector('#tab-settings .settings-footer-row');
                var footerTopRow = document.getElementById('__neo_android_footer_top_row');
                if (footerRow && !footerTopRow) {
                  footerTopRow = document.createElement('div');
                  footerTopRow.id = '__neo_android_footer_top_row';
                  footerTopRow.className = 'neo-settings-footer-top';
                  footerRow.parentNode.insertBefore(footerTopRow, footerRow);
                }
                if (footerTopRow && !document.getElementById('__neo_android_live_island_btn')) {
                  var liveBtn = document.createElement('button');
                  liveBtn.type = 'button';
                  liveBtn.id = '__neo_android_live_island_btn';
                  liveBtn.className = 'btn btn-primary';
                  var liveLeft = document.createElement('span');
                  liveLeft.id = '__neo_android_live_island_label';
                  liveLeft.textContent = '开启灵动岛';
                  liveLeft.style.fontWeight = '600';
                  var liveRight = document.createElement('span');
                  liveRight.id = '__neo_android_live_island_state';
                  liveRight.textContent = '去设置 ›';
                  liveRight.style.cssText = 'font-size:calc(11px * var(--m3-fs, 1));opacity:0.86;font-weight:400;';
                  liveBtn.appendChild(liveLeft);
                  liveBtn.appendChild(liveRight);
                  liveBtn.addEventListener('click', function() {
                    if (window.AndroidLiveUpdateBridge && window.AndroidLiveUpdateBridge.openSettings) {
                      window.AndroidLiveUpdateBridge.openSettings();
                    }
                  });
                  footerTopRow.appendChild(liveBtn);
                }
                var replayBtn = document.getElementById('btnReplayOnboarding');
                if (footerTopRow && replayBtn && replayBtn.parentNode !== footerTopRow) {
                  footerTopRow.appendChild(replayBtn);
                }
                window.__neoAndroidRefreshLiveUpdateBtn = function() {
                  try {
                    if (!window.AndroidLiveUpdateBridge || !window.AndroidLiveUpdateBridge.getStatusJson) return;
                    var info = JSON.parse(window.AndroidLiveUpdateBridge.getStatusJson());
                    var lbl = document.getElementById('__neo_android_live_island_label');
                    var st = document.getElementById('__neo_android_live_island_state');
                    var btn = document.getElementById('__neo_android_live_island_btn');
                    if (btn) {
                      btn.style.display = 'inline-flex';
                      btn.className = info.enabled ? 'btn btn-xs' : 'btn btn-xs btn-primary';
                    }
                    if (lbl) {
                      lbl.textContent = '开启灵动岛';
                    }
                    if (st) {
                      if (info.brandKey === 'samsung') {
                        st.textContent = info.enabled ? '已开启 ›' : '查看步骤 ›';
                      } else {
                        st.textContent = info.enabled ? '已开启 ›' : '去设置 ›';
                      }
                    }
                  } catch (_) {}
                };
                window.__neoAndroidRefreshLiveUpdateBtn();

                if (footerRow && !document.getElementById('__neo_android_check_update_btn')) {
                  var updBtn = document.createElement('button');
                  updBtn.type = 'button';
                  updBtn.id = '__neo_android_check_update_btn';
                  updBtn.className = 'btn btn-xs';
                  updBtn.textContent = '检查更新';
                  updBtn.setAttribute('data-update-mode', 'check');
                  updBtn.addEventListener('click', function() {
                    if (updBtn.disabled) return;
                    if (window.AndroidAppUpdateBridge && window.AndroidAppUpdateBridge.checkUpdate) {
                      window.AndroidAppUpdateBridge.checkUpdate();
                    }
                  });
                  footerRow.insertBefore(updBtn, footerRow.firstChild);
                }
                window.__neoAndroidRefreshMainUpdate = function(rawJson) {
                  try {
                    var info = typeof rawJson === 'string' ? JSON.parse(rawJson) : rawJson;
                    var btn = document.getElementById('__neo_android_check_update_btn');
                    if (!btn || !info) return;
                    if (info.checking) {
                      btn.disabled = true;
                      btn.className = 'btn btn-xs';
                      btn.textContent = '检查中...';
                      btn.setAttribute('data-update-mode', 'checking');
                    } else {
                      btn.disabled = false;
                      btn.className = 'btn btn-xs';
                      btn.textContent = '检查更新';
                      btn.setAttribute('data-update-mode', 'check');
                    }
                  } catch (_) {}
                };
                try {
                  if (window.AndroidAppUpdateBridge && window.AndroidAppUpdateBridge.getStatusJson) {
                    window.__neoAndroidRefreshMainUpdate(window.AndroidAppUpdateBridge.getStatusJson());
                  }
                } catch (_) {}

                // Android-only: place "日志导出" beside "检查更新" in .settings-footer-row (50% / 50%)
                if (footerRow && !document.getElementById('__neo_android_debug_log_btn')) {
                  var dbgBtn = document.createElement('button');
                  dbgBtn.type = 'button';
                  dbgBtn.id = '__neo_android_debug_log_btn';
                  dbgBtn.className = 'btn btn-xs';
                  dbgBtn.textContent = '日志导出';
                  dbgBtn.addEventListener('click', function() {
                    if (window.AndroidDebugLogBridge && window.AndroidDebugLogBridge.exportLogs) {
                      window.AndroidDebugLogBridge.exportLogs();
                    }
                  });
                  footerRow.appendChild(dbgBtn);
                }

                // Android-only: divider + two equal buttons below the 4 footer buttons ([分享XXT助手] | [关于XXT助手])
                if (footerRow && footerRow.parentNode && !document.getElementById('__neo_android_share_app_btn')) {
                  var dividerEl = document.createElement('div');
                  dividerEl.className = 'neo-settings-footer-divider';
                  dividerEl.setAttribute('aria-hidden', 'true');

                  var shareRow = document.createElement('div');
                  shareRow.className = 'neo-settings-footer-share';

                  var shareBtn = document.createElement('button');
                  shareBtn.type = 'button';
                  shareBtn.id = '__neo_android_share_app_btn';
                  shareBtn.className = 'btn btn-xs';
                  shareBtn.textContent = '分享XXT助手';
                  shareBtn.addEventListener('click', function() {
                    var shareUrl = 'https://xxt.reistone.top/';
                    if (window.AndroidShareBridge && window.AndroidShareBridge.shareText) {
                      window.AndroidShareBridge.shareText(shareUrl, '分享XXT助手');
                    } else if (navigator.share) {
                      navigator.share({ title: 'XXT助手', text: shareUrl, url: shareUrl }).catch(function() {});
                    }
                  });

                  var aboutBtn = document.createElement('button');
                  aboutBtn.type = 'button';
                  aboutBtn.id = '__neo_android_about_app_btn';
                  aboutBtn.className = 'btn btn-xs';
                  aboutBtn.textContent = '关于XXT助手';
                  aboutBtn.addEventListener('click', function() {
                    if (window.__neoOpenAboutModal) {
                      window.__neoOpenAboutModal();
                    }
                  });

                  shareRow.appendChild(shareBtn);
                  shareRow.appendChild(aboutBtn);
                  footerRow.parentNode.insertBefore(dividerEl, footerRow.nextSibling);
                  footerRow.parentNode.insertBefore(shareRow, dividerEl.nextSibling);
                }

                // Android-only: lightweight confirm overlay for deleting a download record
                var androidDlConfirmCloseTimer = null;
                function isAndroidDlConfirmMotionReduced() {
                  try {
                    if (document.documentElement && document.documentElement.dataset && document.documentElement.dataset.motion === 'reduced') return true;
                    if (document.documentElement && document.documentElement.classList && document.documentElement.classList.contains('reduce-motion')) return true;
                    return !!(window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches);
                  } catch (_) {
                    return false;
                  }
                }
                function cancelAndroidDlConfirmCloseTimer() {
                  if (androidDlConfirmCloseTimer !== null) {
                    clearTimeout(androidDlConfirmCloseTimer);
                    androidDlConfirmCloseTimer = null;
                  }
                }
                function removeAndroidUpdateDlConfirmImmediate() {
                  cancelAndroidDlConfirmCloseTimer();
                  var ov = document.getElementById('__neo_android_dl_confirm_overlay');
                  if (ov && ov.parentNode) ov.parentNode.removeChild(ov);
                }
                function closeAndroidUpdateDlConfirm(immediate) {
                  if (immediate) {
                    removeAndroidUpdateDlConfirmImmediate();
                    return;
                  }
                  var ov = document.getElementById('__neo_android_dl_confirm_overlay');
                  if (!ov) return;
                  if (ov.classList.contains('modal-closing')) return;
                  if (isAndroidDlConfirmMotionReduced()) {
                    removeAndroidUpdateDlConfirmImmediate();
                    return;
                  }
                  cancelAndroidDlConfirmCloseTimer();
                  ov.classList.add('modal-closing');
                  androidDlConfirmCloseTimer = setTimeout(function() {
                    androidDlConfirmCloseTimer = null;
                    var cur = document.getElementById('__neo_android_dl_confirm_overlay');
                    if (cur === ov) {
                      ov.classList.remove('modal-closing');
                      if (ov.parentNode) ov.parentNode.removeChild(ov);
                    }
                  }, 175);
                }
                function openAndroidUpdateDlConfirm(id, label, active) {
                  removeAndroidUpdateDlConfirmImmediate();
                  var overlay = document.createElement('div');
                  overlay.id = '__neo_android_dl_confirm_overlay';
                  overlay.className = 'android-update-dl-confirm-overlay';
                  overlay.addEventListener('click', function(ev) {
                    if (ev.target === overlay) closeAndroidUpdateDlConfirm();
                  });
                  var card = document.createElement('div');
                  card.className = 'android-update-dl-confirm-card';
                  card.addEventListener('click', function(ev) {
                    if (ev.stopPropagation) ev.stopPropagation();
                  });
                  var titleEl = document.createElement('div');
                  titleEl.className = 'android-update-dl-confirm-title';
                  titleEl.textContent = '删除下载记录';
                  var descEl = document.createElement('div');
                  descEl.className = 'android-update-dl-confirm-desc';
                  descEl.textContent = active
                    ? '确定取消并删除「' + label + '」吗？'
                    : '确定删除「' + label + '」吗？';
                  var actionsEl = document.createElement('div');
                  actionsEl.className = 'android-update-dl-confirm-actions';
                  var cancelEl = document.createElement('button');
                  cancelEl.type = 'button';
                  cancelEl.className = 'btn btn-sm android-update-dl-confirm-btn';
                  cancelEl.textContent = '取消';
                  cancelEl.addEventListener('click', function() {
                    closeAndroidUpdateDlConfirm();
                  });
                  var confirmEl = document.createElement('button');
                  confirmEl.type = 'button';
                  confirmEl.className = 'btn btn-sm btn-danger android-update-dl-confirm-btn';
                  confirmEl.textContent = '确认删除';
                  confirmEl.addEventListener('click', function() {
                    closeAndroidUpdateDlConfirm();
                    try {
                      if (window.AndroidAppUpdateBridge && window.AndroidAppUpdateBridge.deleteDownloadedUpdate) {
                        window.AndroidAppUpdateBridge.deleteDownloadedUpdate(id);
                      }
                    } catch (_) {}
                  });
                  actionsEl.appendChild(cancelEl);
                  actionsEl.appendChild(confirmEl);
                  card.appendChild(titleEl);
                  card.appendChild(descEl);
                  card.appendChild(actionsEl);
                  overlay.appendChild(card);
                  document.body.appendChild(overlay);
                }
                function formatAndroidUpdateDlSpeed(bytesPerSec) {
                  var n = Number(bytesPerSec || 0);
                  if (!isFinite(n) || n < 0) n = 0;
                  if (n >= 1048576) {
                    var mb = (n / 1048576).toFixed(2);
                    if (mb.charAt(mb.length - 1) === '0') mb = mb.substring(0, mb.length - 1);
                    if (mb.charAt(mb.length - 1) === '.') mb = mb.substring(0, mb.length - 1);
                    return mb + ' MB/s';
                  }
                  if (n >= 1024) {
                    return Math.round(n / 1024) + ' KB/s';
                  }
                  return Math.round(n) + ' B/s';
                }

                // Android-only: render in-app update download records right below the 4 settings footer buttons
                window.__neoAndroidRefreshUpdateDownloads = function(rawJson) {
                  try {
                    var parsed = typeof rawJson === 'string' ? (rawJson.trim() ? JSON.parse(rawJson) : []) : rawJson;
                    var list = Array.isArray(parsed) ? parsed : [];
                    var validItems = [];
                    list.forEach(function(rec) {
                      if (rec && typeof rec === 'object') validItems.push(rec);
                    });
                    var anchorFooter =
                      document.querySelector('#tab-settings .neo-settings-footer-share') ||
                      document.querySelector('#tab-settings .settings-footer-row');
                    if (!anchorFooter || !anchorFooter.parentNode) return;
                    var box = document.getElementById('androidUpdateDownloadsBox');
                    if (!box) {
                      box = document.createElement('div');
                      box.id = 'androidUpdateDownloadsBox';
                    }
                    if (anchorFooter.nextSibling !== box) {
                      anchorFooter.parentNode.insertBefore(box, anchorFooter.nextSibling);
                    }
                    while (box.firstChild) {
                      box.removeChild(box.firstChild);
                    }
                    if (!validItems.length) {
                      closeAndroidUpdateDlConfirm();
                      box.classList.add('android-update-downloads-hidden');
                      box.style.display = 'none';
                      return;
                    }
                    box.classList.remove('android-update-downloads-hidden');
                    box.style.display = 'flex';

                    var hasDownloading = false;
                    var totalSpeed = 0;
                    validItems.forEach(function(rec) {
                      var st = String(rec.status || '').toUpperCase();
                      if (st === 'DOWNLOADING') {
                        hasDownloading = true;
                        var sp = Number(rec.speedBytesPerSec || 0);
                        if (isFinite(sp) && sp > 0) totalSpeed += sp;
                      }
                    });

                    var titleBar = document.createElement('div');
                    titleBar.className = 'android-update-dl-titlebar';
                    var titleEl = document.createElement('div');
                    titleEl.className = 'android-update-dl-title';
                    titleEl.textContent = '下载历史';
                    var speedEl = document.createElement('div');
                    speedEl.className = 'android-update-dl-speed' + (hasDownloading ? ' is-active' : '');
                    speedEl.textContent = hasDownloading ? formatAndroidUpdateDlSpeed(totalSpeed) : '';
                    titleBar.appendChild(titleEl);
                    titleBar.appendChild(speedEl);
                    box.appendChild(titleBar);

                    validItems.forEach(function(rec) {
                      var id = String(rec.id || '');
                      var name = String(rec.displayName || rec.id || '更新');
                      var version = String(rec.version || '');
                      if (version && version.charAt(0) !== 'v' && version.charAt(0) !== 'V') {
                        version = 'v' + version;
                      }
                      var status = String(rec.status || '').toUpperCase();
                      var pct = Number(rec.progress || 0);
                      if (!isFinite(pct)) pct = 0;
                      pct = Math.max(0, Math.min(100, Math.round(pct)));

                      var item = document.createElement('div');
                      item.className = 'android-update-dl-item';

                      var mainCol = document.createElement('div');
                      mainCol.className = 'android-update-dl-main';

                      var head = document.createElement('div');
                      head.className = 'android-update-dl-head';

                      var nameWrap = document.createElement('div');
                      nameWrap.className = 'android-update-dl-name-wrap';

                      var nameEl = document.createElement('span');
                      nameEl.className = 'android-update-dl-name';
                      nameEl.textContent = name;
                      nameWrap.appendChild(nameEl);

                      if (version) {
                        var verEl = document.createElement('span');
                        verEl.className = 'android-update-dl-version';
                        verEl.textContent = version;
                        nameWrap.appendChild(verEl);
                      }
                      head.appendChild(nameWrap);

                      var pctEl = document.createElement('span');
                      pctEl.className = 'android-update-dl-pct';
                      if (status === 'COMPLETED') {
                        pctEl.textContent = '已完成 100%';
                      } else if (status === 'FAILED') {
                        pctEl.textContent = '失败';
                      } else if (status === 'PAUSED') {
                        pctEl.textContent = '已暂停 ' + pct + '%';
                      } else {
                        var th = Number(rec.threads || 0);
                        pctEl.textContent = (isFinite(th) && th > 1) ? (pct + '% · ' + th + '线程') : (pct + '%');
                      }
                      head.appendChild(pctEl);
                      mainCol.appendChild(head);

                      var track = document.createElement('div');
                      track.className = 'android-update-dl-track';
                      var bar = document.createElement('div');
                      bar.className = 'android-update-dl-bar' +
                        (status === 'FAILED' ? ' is-failed' : '') +
                        (status === 'PAUSED' ? ' is-paused' : '');
                      bar.style.width = (status === 'COMPLETED' ? 100 : pct) + '%';
                      track.appendChild(bar);
                      mainCol.appendChild(track);

                      if (status === 'FAILED' && rec.error) {
                        var errEl = document.createElement('div');
                        errEl.className = 'android-update-dl-error';
                        errEl.textContent = String(rec.error);
                        mainCol.appendChild(errEl);
                      }
                      item.appendChild(mainCol);

                      var actions = document.createElement('div');
                      actions.className = 'android-update-dl-actions';

                      var primaryBtn = document.createElement('button');
                      primaryBtn.type = 'button';
                      primaryBtn.className = 'btn btn-xs android-update-dl-btn';
                      if (status === 'DOWNLOADING') {
                        primaryBtn.textContent = '暂停';
                        primaryBtn.addEventListener('click', function() {
                          try {
                            if (window.AndroidAppUpdateBridge && window.AndroidAppUpdateBridge.pauseDownloadedUpdate) {
                              window.AndroidAppUpdateBridge.pauseDownloadedUpdate(id);
                            }
                          } catch (_) {}
                        });
                      } else if (status === 'PAUSED') {
                        primaryBtn.className = 'btn btn-xs btn-primary android-update-dl-btn';
                        primaryBtn.textContent = '继续';
                        primaryBtn.addEventListener('click', function() {
                          try {
                            if (window.AndroidAppUpdateBridge && window.AndroidAppUpdateBridge.resumeDownloadedUpdate) {
                              window.AndroidAppUpdateBridge.resumeDownloadedUpdate(id);
                            }
                          } catch (_) {}
                        });
                      } else if (status === 'COMPLETED') {
                        primaryBtn.className = 'btn btn-xs btn-primary android-update-dl-btn';
                        primaryBtn.textContent = '安装';
                        primaryBtn.addEventListener('click', function() {
                          try {
                            if (window.AndroidAppUpdateBridge && window.AndroidAppUpdateBridge.installDownloadedUpdate) {
                              window.AndroidAppUpdateBridge.installDownloadedUpdate(id);
                            }
                          } catch (_) {}
                        });
                      } else {
                        primaryBtn.textContent = '重试';
                        primaryBtn.addEventListener('click', function() {
                          try {
                            if (window.AndroidAppUpdateBridge && window.AndroidAppUpdateBridge.retryDownloadedUpdate) {
                              window.AndroidAppUpdateBridge.retryDownloadedUpdate(id);
                            }
                          } catch (_) {}
                        });
                      }
                      actions.appendChild(primaryBtn);

                      var deleteBtn = document.createElement('button');
                      deleteBtn.type = 'button';
                      deleteBtn.className = 'btn btn-xs android-update-dl-btn android-update-dl-btn-delete';
                      deleteBtn.textContent = '删除';
                      deleteBtn.addEventListener('click', function() {
                        var fullLabel = name + (version ? ' ' + version : '');
                        var active = status === 'DOWNLOADING' || status === 'PAUSED';
                        openAndroidUpdateDlConfirm(id, fullLabel, active);
                      });
                      actions.appendChild(deleteBtn);

                      item.appendChild(actions);
                      box.appendChild(item);
                    });
                  } catch (_) {}
                };

                // Android-only: ensure desktop CLI source rows stay hidden & clear sticky focus on collapsible cards
                ['cfgAgySource', 'cfgClaudeSource', 'cfgCodexSource'].forEach(function(id) {
                  var el = document.getElementById(id);
                  var row = el && el.closest ? el.closest('.form-row') : null;
                  if (row) row.style.display = 'none';
                });
                if (!window.__neoAndroidCardBlurBound) {
                  window.__neoAndroidCardBlurBound = true;
                  document.addEventListener('click', function(ev) {
                    var hdr = ev.target && ev.target.closest ? ev.target.closest('.ai-card-header') : null;
                    if (hdr && typeof hdr.blur === 'function') {
                      setTimeout(function() { try { hdr.blur(); } catch (_) {} }, 120);
                    }
                  }, true);
                  document.addEventListener('focusin', function(ev) {
                    var t = ev.target;
                    if (t && (t.tagName === 'INPUT' || t.tagName === 'TEXTAREA') && typeof t.scrollIntoView === 'function') {
                      setTimeout(function() {
                        try { t.scrollIntoView({ behavior: 'smooth', block: 'center' }); } catch (_) {}
                      }, 220);
                    }
                  }, true);
                }

                // Android-only: polyfill navigator.mediaDevices.getDisplayMedia via native MediaProjection
                // (video-only, ZERO audio capture, exact same 65ms QR scan cadence as Windows)
                if (window.AndroidScreenShare && !window.__neoAndroidScreenSharePolyfilled) {
                  window.__neoAndroidScreenSharePolyfilled = true;
                  var pendingResolve = null;
                  var pendingReject = null;
                  var activeTrack = null;
                  var activeStream = null;
                  var shareCanvas = document.createElement('canvas');
                  shareCanvas.width = 540;
                  shareCanvas.height = 960;
                  var shareCtx = shareCanvas.getContext('2d');
                  var frameImg = new Image();
                  var frameBusy = false;

                  window.__neoAndroidScreenCanvas = shareCanvas;
                  window.__neoAndroidScreenShareActive = false;

                  // Ensure background QR decoding still reads live canvas frames even if <video> pauses in background
                  var origDrawImage = CanvasRenderingContext2D.prototype.drawImage;
                  CanvasRenderingContext2D.prototype.drawImage = function(img) {
                    if (window.__neoAndroidScreenShareActive && img && img.id === 'screenQrVideo' && shareCanvas.width > 0 && shareCanvas.height > 0) {
                      var args = Array.prototype.slice.call(arguments);
                      args[0] = shareCanvas;
                      return origDrawImage.apply(this, args);
                    }
                    return origDrawImage.apply(this, arguments);
                  };

                  window.__neoAndroidScreenShareOnStarted = function(w, h) {
                    try {
                      shareCanvas.width = Math.max(16, w || 540);
                      shareCanvas.height = Math.max(16, h || 960);
                      if (shareCtx) {
                        shareCtx.fillStyle = '#000';
                        shareCtx.fillRect(0, 0, shareCanvas.width, shareCanvas.height);
                      }
                      window.__neoAndroidScreenShareActive = true;
                      var stream = shareCanvas.captureStream ? shareCanvas.captureStream(16) : new MediaStream();
                      var tracks = stream.getVideoTracks ? stream.getVideoTracks() : [];
                      var track = tracks[0] || null;
                      activeStream = stream;
                      activeTrack = track;
                      if (track) {
                        var origStop = track.stop.bind(track);
                        track.stop = function() {
                          window.__neoAndroidScreenShareActive = false;
                          try { window.AndroidScreenShare.stopScreenShare(); } catch (_) {}
                          try { origStop(); } catch (_) {}
                        };
                      }
                      if (pendingResolve) {
                        var resFn = pendingResolve;
                        pendingResolve = null;
                        pendingReject = null;
                        resFn(stream);
                      }
                    } catch (err) {
                      if (pendingReject) {
                        var rejFn = pendingReject;
                        pendingResolve = null;
                        pendingReject = null;
                        rejFn(err);
                      }
                    }
                  };

                  window.__neoAndroidScreenShareOnFrame = function(b64Jpeg) {
                    if (!window.__neoAndroidScreenShareActive || !b64Jpeg || frameBusy) return;
                    frameBusy = true;
                    frameImg.onload = function() {
                      try {
                        if (frameImg.naturalWidth > 0 && frameImg.naturalHeight > 0) {
                          if (shareCanvas.width !== frameImg.naturalWidth || shareCanvas.height !== frameImg.naturalHeight) {
                            shareCanvas.width = frameImg.naturalWidth;
                            shareCanvas.height = frameImg.naturalHeight;
                          }
                          if (shareCtx) {
                            shareCtx.drawImage(frameImg, 0, 0);
                          }
                        }
                      } catch (_) {}
                      frameBusy = false;
                    };
                    frameImg.onerror = function() { frameBusy = false; };
                    frameImg.src = 'data:image/jpeg;base64,' + b64Jpeg;
                  };

                  window.__neoAndroidScreenShareOnError = function(name, msg) {
                    window.__neoAndroidScreenShareActive = false;
                    if (pendingReject) {
                      var rejFn = pendingReject;
                      pendingResolve = null;
                      pendingReject = null;
                      var e = new Error(msg || '屏幕共享失败');
                      e.name = name || 'NotAllowedError';
                      rejFn(e);
                    }
                  };

                  window.__neoAndroidScreenShareOnEnded = function() {
                    window.__neoAndroidScreenShareActive = false;
                    if (activeTrack && typeof activeTrack.onended === 'function') {
                      try { activeTrack.onended(); } catch (_) {}
                    }
                    activeTrack = null;
                    activeStream = null;
                  };

                  if (!navigator.mediaDevices) {
                    try { Object.defineProperty(navigator, 'mediaDevices', { value: {}, configurable: true }); } catch (_) {}
                  }
                  if (navigator.mediaDevices) {
                    navigator.mediaDevices.getDisplayMedia = function() {
                      return new Promise(function(resolve, reject) {
                        pendingResolve = resolve;
                        pendingReject = reject;
                        try {
                          window.AndroidScreenShare.startScreenShare();
                        } catch (err) {
                          pendingResolve = null;
                          pendingReject = null;
                          reject(err);
                        }
                      });
                    };
                  }
                }
              } catch(e) {}
            })();
        """.trimIndent()
    }

    fun buildSwitchTabJs(tabKey: String): String {
        val safeKey = when (tabKey) {
            "sign", "settings" -> tabKey
            else -> "console"
        }
        return """
            (function(){
              try {
                // Auto-collapse all collapsible cards whenever switching major tabs
                document.querySelectorAll('.ai-card').forEach(function(c){
                  c.classList.add('collapsed');
                });
                if (typeof window.__neoCloseSignHistoryDetail === 'function') {
                  window.__neoCloseSignHistoryDetail();
                }
                if (typeof window.__neoCloseAiSettingsSubView === 'function') {
                  window.__neoCloseAiSettingsSubView();
                }
                var btn = document.querySelector('.tab-btn[data-tab="$safeKey"]');
                if (btn) {
                  btn.click();
                } else {
                  document.querySelectorAll('.tab-panel').forEach(function(p){
                    p.classList.toggle('active', p.id === 'tab-$safeKey');
                  });
                }
                if ('$safeKey' === 'settings' && typeof window.__neoOnSettingsTabShown === 'function') {
                  window.__neoOnSettingsTabShown();
                }
              } catch(e) {}
            })();
        """.trimIndent()
    }
}
