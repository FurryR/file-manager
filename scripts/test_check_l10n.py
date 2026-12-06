#!/usr/bin/env python3
"""Fast, filesystem-isolated regressions for check-l10n.py (no Android build)."""
from __future__ import annotations

import contextlib
import importlib.util
import io
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location("check_l10n", Path(__file__).with_name("check-l10n.py"))
checker = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = checker
SPEC.loader.exec_module(checker)


class LocalizationRegressionTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.root_patch = patch.object(checker, "ROOT", self.root)
        self.root_patch.start()
        self.addCleanup(self.root_patch.stop)

    def put(self, path, text):
        target = self.root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")

    def strings(self, module, locale="values", **values):
        body = "".join(f'<string name="{key}">{value}</string>' for key, value in values.items())
        self.put(f"{module}/src/main/res/{locale}/strings.xml", f"<resources>{body}</resources>")

    def source(self, module, text, name="Screen.kt"):
        self.put(f"{module}/build.gradle.kts", "")
        self.put(f"{module}/src/main/java/{name}", text)

    def run_checker(self, *args):
        output = io.StringIO()
        with patch.object(sys, "argv", ["check-l10n.py", *args]), contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            try:
                code = checker.main()
            except SystemExit as error:
                code = error.code
        return code, output.getvalue()

    def test_resource_free_shared_dialogs_do_not_borrow_addon_table(self):
        # Folder dialogs run in the host, not the folder addon's resource table.
        self.strings("app", ok="OK")
        self.strings("addons/folder", copy="Copy")
        self.source("addon-api", 'fun menu() { folderText("copy") }')
        code, output = self.run_checker("--module", "addon-api", "--only", "undefined")
        self.assertEqual(code, 1, output)
        self.assertIn("copy", output)
        self.strings("app", ok="OK", copy="Copy")
        self.assertEqual(self.run_checker("--module", ":addon-api", "--only", "undefined")[0], 0)

    def test_host_only_lookup_does_not_borrow_current_addon_table(self):
        self.strings("app", ok="OK")
        self.strings("addons/folder", copy="Copy")
        self.source("addons/folder", 'fun menu() { context.folderText("copy") }')
        self.assertEqual(self.run_checker("--only", "undefined")[0], 1)

    def test_context_text_and_conditional_keys(self):
        self.strings("app", cancel="Cancel")
        self.strings("addons/example", available="Available")
        self.source("addons/example", '''
            fun menu() {
                ctx.text("missing_direct")
                ctx.text(if (enabled("not_a_key")) "available" else "missing_branch")
                ctx.text("cancel")
            }
        ''')
        code, output = self.run_checker("--only", "undefined")
        self.assertEqual(code, 1, output)
        self.assertIn("missing_direct", output)
        self.assertIn("missing_branch", output)
        self.assertNotIn("not_a_key", output)
        self.assertNotIn("cancel", output)

    def test_parameter_enum_and_constant_keys_are_checked(self):
        self.strings("app", cancel="Cancel")
        self.strings("addons/example", available="Available")
        self.source("addons/example", '''
            private const val MISSING = "missing_constant"
            enum class Sort(val labelKey: String) { NAME("missing_enum"), DATE("available") }
            fun action(labelKey: String) { ctx.text(labelKey) }
            fun menu(choice: Sort) {
                action("missing_parameter")
                ctx.text(choice.labelKey)
                ctx.text(MISSING)
            }
        ''')
        code, output = self.run_checker("--only", "undefined")
        self.assertEqual(code, 1, output)
        for key in ("missing_constant", "missing_enum", "missing_parameter"):
            self.assertIn(key, output)

    def test_unresolved_dynamic_consumer_is_not_silently_skipped(self):
        self.strings("addons/example", available="Available")
        self.source("addons/example", 'fun menu(state: State) { ctx.text(state.runtimeKey) }')
        code, output = self.run_checker("--only", "undefined")
        self.assertEqual(code, 1, output)
        self.assertIn("dynamic", output)
        self.assertIn("runtimeKey", output)

    def test_forwarding_callback_is_checked_at_its_consumers(self):
        self.strings("addons/example", available="Available")
        self.source("addons/example", '''
            fun register() { Provider { key -> app.text(key) } }
            class Provider(private val text: (String) -> String) {
                val label = text("missing_callback_key")
            }
        ''')
        code, output = self.run_checker("--only", "undefined")
        self.assertEqual(code, 1, output)
        self.assertIn("missing_callback_key", output)
        self.assertNotIn("dynamic", output)

    def test_multiline_format_calls_and_java_are_not_missed(self):
        self.strings("addons/example", count="%1$d / %2$s", plain="100%% ready")
        self.source("addons/example", '''
            fun menu() {
                ctx.text(
                    "count"
                ).format(2, "later")
                ctx.text("count", nested(1, 2))
                ctx.text("plain")
                ctx.text("count", 2, "now")
            }
        ''')
        self.source("addons/example", 'class Screen { void menu() { ctx.text("count"); } }', "Other.java")
        code, output = self.run_checker("--only", "args")
        self.assertEqual(code, 1, output)
        self.assertIn("count", output)
        self.assertIn("Other.java", output)
        self.assertNotIn("plain", output)
        self.assertIn("1 argument", output)

    def test_comments_and_nontranslatable_strings(self):
        self.strings("addons/example", label="Label")
        self.put("addons/example/src/main/res/values/fixed.xml", '<resources><string name="brand" translatable="false">Brand</string></resources>')
        self.strings("addons/example", "values-zh", label="标签")
        self.source("addons/example", '''
            // ctx.text("not_a_key")
            /* folderText("not_a_key_either") */
            fun menu() { ctx.text("brand") }
        ''')
        code, output = self.run_checker()
        self.assertEqual(code, 0, output)

    def test_locales_qualifiers_and_format_signatures(self):
        self.strings("addons/example", count="%1$d %2$s")
        self.strings("addons/example", "values-zh", count="%2$s %1$d")
        self.strings("addons/example", "values-ja", count="%1$s %2$s")
        self.strings("addons/example", "values-night", night_only="Night")
        code, output = self.run_checker("--only", "format,missing,extra")
        self.assertEqual(code, 1, output)
        self.assertIn("values-ja", output)
        self.assertNotIn("values-zh", output)
        self.assertNotIn("values-night", output)

    def test_invalid_checks_and_modules_cannot_be_green(self):
        self.strings("app", ok="OK")
        for args in (("--only", "undefiend"), ("--only", ""), ("--only", "missing,typo"), ("--module", ""), ("--module", "absent")):
            with self.subTest(args=args):
                self.assertEqual(self.run_checker(*args)[0], 2)

    def test_malformed_resources_are_an_error_not_a_green_scan(self):
        self.put("app/src/main/res/values/strings.xml", "<resources><string")
        code, output = self.run_checker("--only", "undefined")
        self.assertNotEqual(code, 0, output)

    def test_own_only_identifier_and_wrapper_do_not_borrow_host(self):
        self.strings("app", host_only="Host")
        self.strings("addons/example", label="Label")
        self.source("addons/example", '''
            fun Context.captionText(name: String): String {
                val id = resources.getIdentifier(name, "string", packageName)
                return resources.getString(id)
            }
            fun menu() {
                resources.getIdentifier("host_only", "string", packageName)
                context.captionText("host_only")
            }
        ''')
        code, output = self.run_checker("--only", "undefined")
        self.assertEqual(code, 1, output)
        self.assertEqual(output.count("undefined host_only"), 2, output)

    def test_constructor_label_and_unknown_wrapper_input(self):
        self.strings("addons/example", available="Available")
        self.source("addons/example", '''
            class Action(val id: String, labelKey: String) {
                val label = app.text(labelKey)
            }
            fun menu(state: State) {
                Action("example", "missing_constructor_label")
                Action("example", state.runtimeKey)
            }
        ''')
        code, output = self.run_checker("--only", "undefined")
        self.assertEqual(code, 1, output)
        self.assertIn("missing_constructor_label", output)
        self.assertIn("dynamic", output)
        self.assertIn("runtimeKey", output)

    def test_lookup_in_interpolated_selection_menu_label(self):
        self.strings("app", label="Label")
        self.source("addon-api", '''
            fun menu() { Text("${folderText("missing_selection_label")}: $count") }
        ''')
        code, output = self.run_checker("--only", "undefined")
        self.assertEqual(code, 1, output)
        self.assertIn("missing_selection_label", output)

    def test_enum_else_does_not_recheck_handled_format_branch(self):
        self.strings("addons/example", detail="Failure: %1$s", plain="Failure")
        self.source("addons/example", '''
            enum class Failure(val stringKey: String) { DETAIL("detail"), PLAIN("plain") }
            fun label(error: Failure, reason: String) = when (error) {
                Failure.DETAIL -> ctx.text("detail", reason)
                else -> ctx.text(error.stringKey)
            }
        ''')
        code, output = self.run_checker("--only", "undefined,args")
        self.assertEqual(code, 0, output)

    def test_when_key_checks_whole_branch_not_just_literal_prefix(self):
        self.strings("addons/example", available="Available")
        self.source("addons/example", '''
            fun menu(state: State) {
                ctx.text(when (state.kind) {
                    "not_a_resource" -> "available"
                    else -> "missing_when_branch"
                })
                ctx.text(when (state.kind) {
                    "not_a_resource" -> "available" + state.suffix
                    else -> "available"
                })
            }
        ''')
        code, output = self.run_checker("--only", "undefined")
        self.assertEqual(code, 1, output)
        self.assertIn("undefined missing_when_branch", output)
        self.assertIn("dynamic", output)


if __name__ == "__main__":
    unittest.main()
