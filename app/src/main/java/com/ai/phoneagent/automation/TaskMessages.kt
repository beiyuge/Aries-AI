package com.ai.phoneagent.automation

import android.content.res.Resources
import com.ai.phoneagent.R
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Render the closed aries_core::TaskMessage protocol. Only model output and
 * observed values are data. Never look up resources by an external string. */
internal fun Resources.taskMessage(message: JsonObject): String {
    fun arg(key: String) = message.string(key)
    return when (val code = arg("code")) {
        "model" -> arg("text")
        "observed" -> getString(
            R.string.task_message_observed, arg("package"),
            message.getValue("labels").jsonArray.joinToString("\n· ") { it.jsonPrimitive.content },
        )
        "blocked" -> getString(when (arg("cause")) {
            "model_credentials" -> R.string.task_message_blocked_model_credentials
            "model_access" -> R.string.task_message_blocked_model_access
            "system_permission" -> R.string.task_message_blocked_system_permission
            "accessibility_lost" -> R.string.task_message_blocked_accessibility_lost
            "shizuku_lost" -> R.string.task_message_blocked_shizuku_lost
            "protected_surface" -> R.string.task_message_blocked_protected_surface
            "review_changed" -> R.string.task_message_blocked_review_changed
            else -> error("Unknown task blocker")
        })
        "tool_failure" -> {
            val reason = getString(when (arg("notice")) {
                "tool_unknown" -> R.string.task_message_tool_unknown
                "tool_display_locked" -> R.string.task_message_tool_display_locked
                "tool_no_surface" -> R.string.task_message_tool_no_surface
                "tool_read_required" -> R.string.task_message_tool_read_required
                "tool_image_required" -> R.string.task_message_tool_image_required
                "tool_no_image" -> R.string.task_message_tool_no_image
                "tool_focus" -> R.string.task_message_tool_focus
                "tool_no_app" -> R.string.task_message_tool_no_app
                "tool_clock" -> R.string.task_message_tool_clock
                "tool_list" -> R.string.task_message_tool_list
                "tool_verify" -> R.string.task_message_tool_verify
                "tool_no_repeat" -> R.string.task_message_tool_no_repeat
                "stale" -> R.string.task_message_tool_stale
                "tool_unsupported" -> R.string.task_message_tool_unsupported
                "tool_error" -> R.string.task_message_tool_error
                "retry_tools", "smart_need_tool" -> R.string.task_message_tool_error
                else -> R.string.task_message_tool_precondition
            })
            if (message.effectFlag("repeated")) getString(R.string.task_message_tool_repeated, reason) else reason
        }
        "alarm_verified" -> getString(R.string.task_message_alarm_verified, arg("time"))
        "list_row" -> {
            val column = message.getValue("column").jsonPrimitive.contentOrNull
            if (column == null) getString(R.string.task_message_list_row, arg("list"), arg("row"))
            else getString(R.string.task_message_list_cell, arg("list"), arg("row"), column)
        }
        "list_text" -> getString(R.string.task_message_list_text, arg("list"))
        "list_scrolled" -> getString(R.string.task_message_list_scrolled, arg("list"))
        "confirm_query" -> {
            val count = message.getValue("count").jsonPrimitive.int
            val scope = getString(
                if (message.effectFlag("page")) R.string.task_message_query_page
                else R.string.task_message_query_package,
            )
            if (count > 1) getString(R.string.task_message_confirm_queries, arg("package"), count, scope)
            else getString(R.string.task_message_confirm_query, arg("package"), scope)
        }
        "confirm_read" -> getString(
            if (message.effectFlag("cloud")) R.string.task_message_confirm_read_cloud
            else R.string.task_message_confirm_read_local,
            arg("package"),
        )
        "confirm_launch" -> getString(R.string.task_message_confirm_launch, arg("package"))
        "confirm_save" -> getString(R.string.task_message_confirm_save, arg("package"), arg("time"))
        "confirm_time" -> getString(R.string.task_message_confirm_time, arg("package"), arg("time"))
        "confirm_action" -> actionPrompt(message)
        else -> getString(when (code) {
            "alarm_other_display" -> R.string.task_message_alarm_other_display
            "background_requires_shizuku" -> R.string.task_message_background_requires_shizuku
            "cancelled" -> R.string.task_message_cancelled
            "idle_timeout" -> R.string.task_message_idle_timeout
            "invalid_task" -> R.string.task_message_invalid_task
            "missing_inspection_target" -> R.string.task_message_missing_inspection_target
            "display_request_failed" -> R.string.task_message_display_request_failed
            "display_missing" -> R.string.task_message_display_missing
            "background_unavailable" -> R.string.task_message_background_unavailable
            "foreground_unavailable" -> R.string.task_message_foreground_unavailable
            "inspection_unverified" -> R.string.task_message_inspection_unverified
            "app_mismatch" -> R.string.task_message_app_mismatch
            "startup_order" -> R.string.task_message_startup_order
            "device_timeout" -> R.string.task_message_device_timeout
            "model_timeout" -> R.string.task_message_model_timeout
            "empty_goal" -> R.string.task_message_empty_goal
            "inspection_unbound" -> R.string.task_message_inspection_unbound
            "request_failed" -> R.string.task_message_request_failed
            "invalid_scroll_receipt" -> R.string.task_message_invalid_scroll_receipt
            "event_order" -> R.string.task_message_event_order
            "approval_expired" -> R.string.task_message_approval_expired
            "model_limit" -> R.string.task_message_model_limit
            "empty_read" -> R.string.task_message_empty_read
            "no_progress" -> R.string.task_message_no_progress
            "no_report" -> R.string.task_message_no_report
            "invalid_tools" -> R.string.task_message_invalid_tools
            "enter_secret" -> R.string.task_message_enter_secret
            "invalid_wait" -> R.string.task_message_invalid_wait
            "step_limit" -> R.string.task_message_step_limit
            "scroll_mismatch" -> R.string.task_message_scroll_mismatch
            "swipe_mismatch" -> R.string.task_message_swipe_mismatch
            "inspection_only" -> R.string.task_message_inspection_only
            "picker_missing" -> R.string.task_message_picker_missing
            "target_unstable" -> R.string.task_message_target_unstable
            "picker_unconfirmed" -> R.string.task_message_picker_unconfirmed
            "list_denied" -> R.string.task_message_list_denied
            "dispatch_denied" -> R.string.task_message_dispatch_denied
            "rejected" -> R.string.task_message_rejected
            "empty_answer" -> R.string.task_message_empty_answer
            "interaction_expired" -> R.string.task_message_interaction_expired
            "inspection_wrong_app" -> R.string.task_message_inspection_wrong_app
            "alarm_editor_missing" -> R.string.task_message_alarm_editor_missing
            "alarm_editor_lost" -> R.string.task_message_alarm_editor_lost
            "verify_action" -> R.string.task_message_verify_action
            "alarm_editor_changed" -> R.string.task_message_alarm_editor_changed
            "app_not_open" -> R.string.task_message_app_not_open
            "window_unreadable" -> R.string.task_message_window_unreadable
            "scroll_window_changed" -> R.string.task_message_scroll_window_changed
            "background_unreadable" -> R.string.task_message_background_unreadable
            "swipe_verified" -> R.string.task_message_swipe_verified
            "swipe_unverified" -> R.string.task_message_swipe_unverified
            "clock_unverified" -> R.string.task_message_clock_unverified
            "clock_not_open" -> R.string.task_message_clock_not_open
            "clock_unreadable" -> R.string.task_message_clock_unreadable
            "clock_no_picker" -> R.string.task_message_clock_no_picker
            "clock_already_requested" -> R.string.task_message_clock_already_requested
            "alarm_exists" -> R.string.task_message_alarm_exists
            "clock_missing_entry" -> R.string.task_message_clock_missing_entry
            "clock_entry_changed" -> R.string.task_message_clock_entry_changed
            "clock_target_mismatch" -> R.string.task_message_clock_target_mismatch
            "clock_save_unavailable" -> R.string.task_message_clock_save_unavailable
            "clock_submitted" -> R.string.task_message_clock_submitted
            "clock_unknown" -> R.string.task_message_clock_unknown
            "clock_list_unknown" -> R.string.task_message_clock_list_unknown
            "clock_save_unknown" -> R.string.task_message_clock_save_unknown
            "picker_changed" -> R.string.task_message_picker_changed
            "picker_unknown" -> R.string.task_message_picker_unknown
            "picker_unmoved" -> R.string.task_message_picker_unmoved
            "picker_unexpected" -> R.string.task_message_picker_unexpected
            "picker_time_changed" -> R.string.task_message_picker_time_changed
            "picker_limit" -> R.string.task_message_picker_limit
            "picker_direction" -> R.string.task_message_picker_direction
            "system_manual" -> R.string.task_message_system_manual
            "protected_manual" -> R.string.task_message_protected_manual
            "system_denied" -> R.string.task_message_system_denied
            "sensitive_manual" -> R.string.task_message_sensitive_manual
            "sensitive_action" -> R.string.task_message_sensitive_action
            "alarm_save_unverified" -> R.string.task_message_alarm_save_unverified
            "alarm_invalid_time" -> R.string.task_message_alarm_invalid_time
            "handoff_manual" -> R.string.task_message_handoff_manual
            "credential_manual" -> R.string.task_message_credential_manual
            "list_position" -> R.string.task_message_list_position
            "list_dispatch_failed" -> R.string.task_message_list_dispatch_failed
            "list_window_changed" -> R.string.task_message_list_window_changed
            "list_lost" -> R.string.task_message_list_lost
            "list_ambiguous" -> R.string.task_message_list_ambiguous
            "list_unmoved" -> R.string.task_message_list_unmoved
            "list_unverified" -> R.string.task_message_list_unverified
            "list_unknown" -> R.string.task_message_list_unknown
            "list_limit" -> R.string.task_message_list_limit
            "list_cell_missing" -> R.string.task_message_list_cell_missing
            "list_no_rows" -> R.string.task_message_list_no_rows
            "list_overshot" -> R.string.task_message_list_overshot
            "list_boundary" -> R.string.task_message_list_boundary
            "list_repeated" -> R.string.task_message_list_repeated
            "display_invalid" -> R.string.task_message_display_invalid
            else -> error("Unknown task message")
        })
    }
}

private fun Resources.actionPrompt(message: JsonObject): String {
    val target = message.getValue("target").jsonObject
    val hint = when (target.string("kind")) {
        "label" -> getString(R.string.task_message_confirm_label, target.string("value"))
        "position" -> getString(R.string.task_message_confirm_position, target.string("value"))
        "none" -> ""
        else -> error("Unknown confirmation target")
    }
    val input = message.getValue("input").jsonObject
    val kind = input.string("kind")
    val verb = getString(when (kind) {
        "type" -> R.string.task_message_input_type
        "swipe" -> R.string.task_message_input_swipe
        "tap" -> R.string.task_message_input_tap
        "double_tap" -> R.string.task_message_input_double_tap
        "long_press" -> R.string.task_message_input_long_press
        "other" -> R.string.task_message_input_other
        else -> error("Unknown confirmation input")
    })
    val warning = when (message.getValue("warning").jsonPrimitive.contentOrNull) {
        null -> null
        "send" -> R.string.task_message_warning_send
        "pay" -> R.string.task_message_warning_pay
        "grant" -> R.string.task_message_warning_grant
        "destructive" -> R.string.task_message_warning_destructive
        else -> error("Unknown confirmation warning")
    }
    return buildString {
        if (warning != null) appendLine(getString(warning))
        append(getString(R.string.task_message_confirm_action, message.string("package"), verb, hint))
        when (kind) {
            "type" -> append('\n').append(getString(R.string.task_message_input_text, input.string("text")))
            "swipe" -> append('\n').append(
                getString(R.string.task_message_input_points, input.string("start"), input.string("end")),
            )
        }
    }
}
