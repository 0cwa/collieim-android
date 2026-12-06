#!/usr/bin/env python3
"""Enforce TrailBlazer Beta feature gating across layers.toml, CollieFlags, and git PR history."""

import argparse
from pathlib import Path
import re
import subprocess
import sys
import tomllib


CATALOG_PATH = "tooling/layers.toml"
FLAGS_PATH = "app/src/main/java/org/thoughtcrime/securesms/flags/CollieFlags.kt"
PROD_SOURCE_ROOTS = ("app/src/main", "feature", "core", "lib")
ADHOC_ALLOWED_PATHS = {
    FLAGS_PATH,
    "app/src/main/java/org/thoughtcrime/securesms/main/setup/ProjectLogUi.kt",
}
VALID_EDITIONS = {"beta", "stable"}
VALID_FLAG_EXPRS = {"BuildConfig.TRAILBLAZER_BETA", "true", "false"}

FLAG_PROPERTY_RE = re.compile(
    r"\bval\s+([A-Za-z_][A-Za-z0-9_]*)\s*:\s*Boolean\b\s*(?:get\(\)\s*=\s*|=)\s*([^\n;]+)"
)
ADHOC_EDITION_RE = re.compile(
    r'\bBuildConfig\.TRAILBLAZER_BETA\b'
    r'|\b(?:BuildConfig\.)?BUILD_TYPE\b\s*[!=]=\s*["\']beta["\']'
    r'|["\']beta["\']\s*[!=]=\s*\b(?:BuildConfig\.)?BUILD_TYPE\b'
)
UI_SURFACE_PATTERNS = (
    ("settings row", re.compile(r"\bRows\.(?:ToggleRow|TextRow|RadioRow)\b")),
    ("Collie settings italic marker", re.compile(r"\basCollieSettingTitle\b|\bDSLSettingsText\.ItalicModifier\b")),
    ("settings test tag", re.compile(r"\bconst\s+val\s+(?:ROW_|BUTTON_|TOGGLE_|SECTION_|PREF_|SETTING_)\w+\b")),
    ("XML preference entry", re.compile(r"<(?:Switch|List|CheckBox|MultiSelectList)?Preference\b")),
    ("UI screen class", re.compile(r"\b(?:class|object)\s+\w+(?:Activity|Fragment|BottomSheetDialogFragment|DialogFragment)\b")),
    ("settings route", re.compile(r"\b(?:data\s+class|object)\s+\w+[^:\n]*:\s*AppSettingsRoute\b")),
    (
        "screen/dialog composable",
        re.compile(
            r"^\s*(?:(?:@\w+(?:\([^)]*\))?)\s+)*(?:private\s+|internal\s+|public\s+)?fun\s+[A-Z]\w*(?:Screen|Dialog|Sheet)\s*\("
        ),
    ),
)
UI_DIFF_FILE_RE = re.compile(r"^(?:app/src/main|feature/[^/]+/src/main)/.*\.(?:kt|java|xml)$")
PREF_VALUES_FILE_RE = re.compile(r"^app/src/main/java/.*/keyvalue/.*Values\.(?:kt|java)$")
PREF_KEY_RE = re.compile(
    r'\b(?:private\s+|internal\s+|public\s+)?(?:const\s+)?(?:val|static\s+final\s+String)\s+[A-Z][A-Z0-9_]*\s*=\s*"[^"]+"'
)
# Only check collie_*.xml string additions (soft-fork isolated feature strings) so ordinary copy edits in
# strings.xml bug fixes do not produce noisy false positives.
COLLIE_STRING_XML_RE = re.compile(r"^(?:app|feature/[^/]+)/src/main/res/values[^/]*/collie_[^/]+\.xml$")
XML_STRING_RE = re.compile(r"<(?:string|plurals)\b[^>]*\bname=")


def _strip_comments(source: str) -> str:
    """Remove Kotlin/Java /* ... */ and // ... comments while preserving line breaks."""
    out: list[str] = []
    i = 0
    n = len(source)
    in_string = False
    while i < n:
        ch = source[i]
        if in_string:
            out.append(ch)
            if ch == "\\" and i + 1 < n:
                out.append(source[i + 1])
                i += 2
                continue
            if ch == '"':
                in_string = False
            i += 1
        elif ch == '"':
            in_string = True
            out.append(ch)
            i += 1
        elif source.startswith("/*", i):
            end = source.find("*/", i + 2)
            i = n if end == -1 else end + 2
        elif source.startswith("//", i):
            end = source.find("\n", i + 2)
            if end == -1:
                break
            out.append("\n")
            i = end + 1
        else:
            out.append(ch)
            i += 1
    return "".join(out)


def parse_collie_flags(text: str) -> dict[str, str]:
    """Parse boolean feature flags and their constant/BuildConfig expressions from CollieFlags.kt."""
    cleaned = _strip_comments(text)
    header = re.search(r"\bobject\s+CollieFlags\s*\{", cleaned)
    if header is None:
        raise ValueError(f"{FLAGS_PATH}: missing 'object CollieFlags'")
    depth = 1
    pos = header.end()
    while pos < len(cleaned) and depth > 0:
        if cleaned[pos] == "{":
            depth += 1
        elif cleaned[pos] == "}":
            depth -= 1
        pos += 1
    if depth != 0:
        raise ValueError(f"{FLAGS_PATH}: unterminated 'object CollieFlags'")
    body = cleaned[header.end():pos - 1]

    flags: dict[str, str] = {}
    for match in FLAG_PROPERTY_RE.finditer(body):
        name, expr = match.group(1), match.group(2).strip()
        if name in flags:
            raise ValueError(f"{FLAGS_PATH}: duplicate flag '{name}'")
        if expr not in VALID_FLAG_EXPRS:
            raise ValueError(
                f"{FLAGS_PATH}: flag '{name}' has unsupported expression {expr!r}; "
                f"expected one of {sorted(VALID_FLAG_EXPRS)}"
            )
        flags[name] = expr
    if not flags:
        raise ValueError(f"{FLAGS_PATH}: found zero boolean flags")
    return flags


def parse_layers_catalog(text: str) -> dict[str, dict]:
    """Parse [layers] entries from tooling/layers.toml."""
    data = tomllib.loads(text)
    layers = data.get("layers")
    if not isinstance(layers, dict):
        raise ValueError(f"{CATALOG_PATH}: missing [layers] table")
    return layers


def _flag_ref_pattern(flag_name: str) -> re.Pattern[str]:
    pascal = flag_name[0].upper() + flag_name[1:]
    return re.compile(
        rf"\bCollieFlags\s*\.\s*(?:{re.escape(flag_name)}\b|INSTANCE\s*\.\s*get{re.escape(pascal)}\s*\()"
    )


def _iter_prod_source_files(repo_root: Path):
    """Yield production Kotlin/Java source files under app, feature, core, and lib main source sets."""
    for rel_root in PROD_SOURCE_ROOTS:
        base = repo_root / rel_root
        if not base.exists():
            continue
        if rel_root.endswith("src/main"):
            for path in base.rglob("*"):
                if path.is_file() and path.suffix in {".kt", ".java"}:
                    yield path
        else:
            for src_main in base.glob("*/src/main"):
                for path in src_main.rglob("*"):
                    if path.is_file() and path.suffix in {".kt", ".java"}:
                        yield path


def check_catalog_and_tree(repo_root: Path) -> list[str]:
    """Verify layers.toml schema, CollieFlags parity, production references, and no ad-hoc edition checks."""
    errors: list[str] = []
    catalog_file = repo_root / CATALOG_PATH
    flags_file = repo_root / FLAGS_PATH
    if not catalog_file.is_file():
        return [f"Missing {CATALOG_PATH}"]
    if not flags_file.is_file():
        return [f"Missing {FLAGS_PATH}"]

    try:
        layers = parse_layers_catalog(catalog_file.read_text(encoding="utf-8"))
        flags = parse_collie_flags(flags_file.read_text(encoding="utf-8"))
    except (OSError, ValueError, tomllib.TOMLDecodeError) as error:
        return [str(error)]

    prod_texts: dict[str, str] = {}
    for path in _iter_prod_source_files(repo_root):
        rel = path.relative_to(repo_root).as_posix()
        text = path.read_text(encoding="utf-8", errors="replace")
        prod_texts[rel] = _strip_comments(text)

    beta_flag_owners: dict[str, str] = {}
    for layer_name, entry in layers.items():
        if not isinstance(entry, dict):
            errors.append(f"{CATALOG_PATH}: layer '{layer_name}' must be a table")
            continue
        kind = entry.get("kind")
        if kind != "feature":
            if "edition" in entry or "flag" in entry:
                errors.append(f"{CATALOG_PATH}: non-feature layer '{layer_name}' must not set edition or flag")
            continue

        edition = entry.get("edition")
        if edition not in VALID_EDITIONS:
            errors.append(
                f"{CATALOG_PATH}: feature layer '{layer_name}' must declare edition = \"beta\" or \"stable\""
            )
            continue

        flag = entry.get("flag")
        if edition == "beta":
            if not isinstance(flag, str) or not flag:
                errors.append(f"{CATALOG_PATH}: beta feature layer '{layer_name}' must declare flag = \"<CollieFlagsProperty>\"")
                continue
            if flag in beta_flag_owners:
                errors.append(
                    f"{CATALOG_PATH}: flag '{flag}' is assigned to multiple beta layers "
                    f"('{beta_flag_owners[flag]}' and '{layer_name}')"
                )
            else:
                beta_flag_owners[flag] = layer_name
            if flag not in flags:
                errors.append(f"{CATALOG_PATH}: beta feature '{layer_name}' names missing flag CollieFlags.{flag}")
                continue
            if flags[flag] != "BuildConfig.TRAILBLAZER_BETA":
                errors.append(
                    f"{CATALOG_PATH}: beta feature '{layer_name}' requires CollieFlags.{flag} = "
                    f"BuildConfig.TRAILBLAZER_BETA (found {flags[flag]})"
                )
            ref_re = _flag_ref_pattern(flag)
            has_ref = any(
                rel != FLAGS_PATH and ref_re.search(cleaned)
                for rel, cleaned in prod_texts.items()
            )
            if not has_ref:
                errors.append(
                    f"Orphan gate: beta feature '{layer_name}' flag CollieFlags.{flag} has no production code references"
                )
        else:
            if flag is not None:
                if not isinstance(flag, str) or flag not in flags:
                    errors.append(f"{CATALOG_PATH}: stable feature '{layer_name}' names missing flag CollieFlags.{flag}")
                elif flags[flag] == "BuildConfig.TRAILBLAZER_BETA":
                    errors.append(
                        f"{CATALOG_PATH}: stable feature '{layer_name}' cannot point to Beta-gated "
                        f"CollieFlags.{flag} = BuildConfig.TRAILBLAZER_BETA"
                    )

    for flag_name, expr in flags.items():
        if expr == "BuildConfig.TRAILBLAZER_BETA" and flag_name not in beta_flag_owners:
            errors.append(
                f"{FLAGS_PATH}: Beta-gated flag CollieFlags.{flag_name} has no edition = \"beta\" layer in {CATALOG_PATH}"
            )

    for rel, cleaned in sorted(prod_texts.items()):
        if rel in ADHOC_ALLOWED_PATHS:
            continue
        match = ADHOC_EDITION_RE.search(cleaned)
        if match:
            errors.append(
                f"{rel}: ad-hoc edition check ({match.group(0)}) outside {FLAGS_PATH}; "
                "centralize feature gates in CollieFlags.kt"
            )

    return errors


def _git(repo_root: Path, *args: str, input_text: str | None = None) -> str:
    return subprocess.check_output(
        ["git", "-C", str(repo_root), *args],
        text=True,
        encoding="utf-8",
        errors="replace",
        input=input_text,
    )


def _git_show_optional(repo_root: Path, rev: str, path: str) -> str | None:
    proc = subprocess.run(
        ["git", "-C", str(repo_root), "show", f"{rev}:{path}"],
        text=True,
        encoding="utf-8",
        errors="replace",
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
    )
    return proc.stdout if proc.returncode == 0 else None


def _trailer_values(repo_root: Path, message: str, key: str) -> list[str]:
    parsed = _git(repo_root, "interpret-trailers", "--parse", input_text=message)
    values = []
    for line in parsed.splitlines():
        name, sep, value = line.partition(":")
        if sep and name.lower() == key.lower():
            stripped = value.strip()
            if stripped:
                values.append(stripped)
    return values


def _merge_base(repo_root: Path, base_sha: str, head_sha: str) -> str:
    return _git(repo_root, "merge-base", base_sha, head_sha).splitlines()[0].strip()


def _layer_kind(layer_name: str, base_layers: dict[str, dict], head_layers: dict[str, dict]) -> str | None:
    base_entry = base_layers.get(layer_name)
    if isinstance(base_entry, dict) and base_entry.get("kind"):
        return base_entry.get("kind")
    head_entry = head_layers.get(layer_name)
    if isinstance(head_entry, dict):
        return head_entry.get("kind")
    return None


def _is_upstream_layer(layer_name: str, base_layers: dict[str, dict], head_layers: dict[str, dict]) -> bool:
    return layer_name == "upgrade" or _layer_kind(layer_name, base_layers, head_layers) == "upstream"


def _is_base_sync_merge(repo_root: Path, base_sha: str, parents: list[str]) -> bool:
    """Return True for merges whose non-first parents are already ancestors of base_sha."""
    if len(parents) < 2:
        return False
    return all(
        not _git(repo_root, "rev-list", parent, f"^{base_sha}").strip()
        for parent in parents[1:]
    )


def _collect_pr_commits(
    repo_root: Path,
    base_sha: str,
    head_sha: str,
    base_layers: dict[str, dict],
    head_layers: dict[str, dict],
) -> tuple[list[str], set[str], list[str]]:
    """Return (non-upstream PR commits including merges, upstream merge commits, non-upstream Collie commits)."""
    upstream_commits: set[str] = set()
    upstream_merges: set[str] = set()
    for merge in _git(repo_root, "rev-list", "--merges", "--topo-order", f"{base_sha}..{head_sha}").splitlines():
        if merge in upstream_commits:
            continue
        msg = _git(repo_root, "show", "-s", "--format=%B", merge)
        has_upstream_trailer = bool(_trailer_values(repo_root, msg, "Upstream"))
        merge_layers = _trailer_values(repo_root, msg, "Layer")
        has_upstream_layer = any(_is_upstream_layer(layer, base_layers, head_layers) for layer in merge_layers)
        if has_upstream_trailer or has_upstream_layer:
            parents = _git(repo_root, "show", "-s", "--format=%P", merge).split()
            if len(parents) == 2:
                upstream_merges.add(merge)
                upstream_commits.update(
                    _git(repo_root, "rev-list", parents[1], f"^{base_sha}").splitlines()
                )

    pr_commits = [
        commit
        for commit in _git(repo_root, "rev-list", "--topo-order", f"{base_sha}..{head_sha}").splitlines()
        if commit not in upstream_commits
    ]

    collie_commits: list[str] = []
    for commit in pr_commits:
        if commit in upstream_merges:
            continue
        parents = _git(repo_root, "show", "-s", "--format=%P", commit).split()
        if _is_base_sync_merge(repo_root, base_sha, parents):
            continue
        msg = _git(repo_root, "show", "-s", "--format=%B", commit)
        layers = _trailer_values(repo_root, msg, "Layer")
        if layers and all(_is_upstream_layer(layer, base_layers, head_layers) for layer in layers):
            continue
        collie_commits.append(commit)

    return pr_commits, upstream_merges, collie_commits


def _strip_xml_comment_line(content: str, in_comment: bool) -> tuple[str, bool]:
    """Strip single-line and multiline XML comments without relying on regexes."""
    out: list[str] = []
    pos = 0
    n = len(content)
    while pos < n:
        if in_comment:
            end = content.find("-->", pos)
            if end == -1:
                return "".join(out), True
            in_comment = False
            pos = end + 3
        else:
            start = content.find("<!--", pos)
            if start == -1:
                out.append(content[pos:])
                break
            out.append(content[pos:start])
            in_comment = True
            pos = start + 4
    return "".join(out), in_comment


def _strip_diff_line_comments(
    rel_path: str,
    content: str,
    xml_in_comment: bool = False,
) -> tuple[str, bool]:
    if rel_path.endswith(".xml"):
        return _strip_xml_comment_line(content, xml_in_comment)
    if content.lstrip().startswith("*"):
        return "", False
    return _strip_comments(content), False


def _line_ui_signals(rel_path: str, cleaned_content: str) -> list[str]:
    signals = [label for label, pattern in UI_SURFACE_PATTERNS if pattern.search(cleaned_content)]
    if PREF_VALUES_FILE_RE.match(rel_path) and PREF_KEY_RE.search(cleaned_content):
        signals.append("preference key")
    if COLLIE_STRING_XML_RE.match(rel_path) and XML_STRING_RE.search(cleaned_content):
        signals.append("Collie string resource")
    return signals


def _tally_diff_per_file(diff_text: str, per_file: dict[str, dict]) -> None:
    current_file = ""
    xml_in_comment = {"+": False, "-": False}
    for line in diff_text.splitlines():
        if line.startswith("diff --git "):
            current_file = ""
            xml_in_comment = {"+": False, "-": False}
        elif line.startswith("+++ b/"):
            current_file = line[6:]
            xml_in_comment = {"+": False, "-": False}
        elif line.startswith("--- a/") and not current_file:
            current_file = line[6:]
            xml_in_comment = {"+": False, "-": False}
        elif line.startswith("@@ "):
            xml_in_comment = {"+": False, "-": False}
        elif not current_file or not UI_DIFF_FILE_RE.match(current_file) or current_file == FLAGS_PATH:
            continue
        elif line.startswith("+") and not line.startswith("+++"):
            tally = per_file.setdefault(current_file, {"added": {}, "removed": {}, "collie_flags": 0})
            cleaned, xml_in_comment["+"] = _strip_diff_line_comments(
                current_file, line[1:], xml_in_comment["+"]
            )
            if not current_file.endswith(".xml") and "CollieFlags." in cleaned:
                tally["collie_flags"] += 1
            for label in _line_ui_signals(current_file, cleaned):
                tally["added"][label] = tally["added"].get(label, 0) + 1
        elif line.startswith("-") and not line.startswith("---"):
            tally = per_file.setdefault(current_file, {"added": {}, "removed": {}, "collie_flags": 0})
            cleaned, xml_in_comment["-"] = _strip_diff_line_comments(
                current_file, line[1:], xml_in_comment["-"]
            )
            for label in _line_ui_signals(current_file, cleaned):
                tally["removed"][label] = tally["removed"].get(label, 0) + 1


def _check_new_ui_leakage(
    repo_root: Path,
    merge_base_sha: str,
    head_sha: str,
    upstream_merges: set[str],
    collie_commits: list[str],
    commit_layers: set[str],
    head_layers: dict[str, dict],
    exempt_reasons: list[str],
) -> list[str]:
    if exempt_reasons or not collie_commits:
        return []

    feature_layers = {
        layer
        for layer in commit_layers
        if isinstance(head_layers.get(layer), dict) and head_layers[layer].get("kind") == "feature"
    }
    stable_or_unflagged = (
        not feature_layers
        or any(head_layers[layer].get("edition") != "beta" for layer in feature_layers)
    )
    if not stable_or_unflagged:
        return []

    per_file: dict[str, dict] = {}
    if upstream_merges:
        for commit in collie_commits:
            parents = _git(repo_root, "show", "-s", "--format=%P", commit).split()
            if len(parents) == 1:
                diff = _git(
                    repo_root,
                    "diff",
                    "--no-ext-diff",
                    "-U0",
                    parents[0],
                    commit,
                    "--",
                    "app/src/main",
                    "feature",
                )
                _tally_diff_per_file(diff, per_file)
    else:
        diff = _git(
            repo_root,
            "diff",
            "--no-ext-diff",
            "-U0",
            merge_base_sha,
            head_sha,
            "--",
            "app/src/main",
            "feature",
        )
        _tally_diff_per_file(diff, per_file)

    total_collie_flags = sum(tally["collie_flags"] for tally in per_file.values())
    errors: list[str] = []
    for rel_path, tally in sorted(per_file.items()):
        leaked_kinds = [
            label
            for label, count in tally["added"].items()
            if count - tally["removed"].get(label, 0) > 0
        ]
        if not leaked_kinds:
            continue
        is_gated = total_collie_flags > 0 if rel_path.endswith(".xml") else tally["collie_flags"] > 0
        if not is_gated:
            kinds_desc = ", ".join(leaked_kinds)
            errors.append(
                f"{rel_path}: potential un-gated UI/preference addition ({kinds_desc}) without "
                "a CollieFlags gate in this file or 'Gating-Exempt: <reason>' trailer"
            )
    return errors


def check_git_history(repo_root: Path, base: str, head: str) -> list[str]:
    """Validate new features, promotion lockstep, and UI gating across git commits base..head."""
    errors: list[str] = []
    try:
        base_sha = _git(repo_root, "rev-parse", "--verify", f"{base}^{{commit}}").strip()
        head_sha = _git(repo_root, "rev-parse", "--verify", f"{head}^{{commit}}").strip()
        merge_base_sha = _merge_base(repo_root, base_sha, head_sha)
    except (subprocess.CalledProcessError, IndexError) as error:
        return [f"Cannot resolve git range {base}..{head}: {error}"]

    base_catalog_text = _git_show_optional(repo_root, merge_base_sha, CATALOG_PATH)
    head_catalog_text = _git_show_optional(repo_root, head_sha, CATALOG_PATH)
    base_flags_text = _git_show_optional(repo_root, merge_base_sha, FLAGS_PATH)
    head_flags_text = _git_show_optional(repo_root, head_sha, FLAGS_PATH)

    if head_catalog_text is None or head_flags_text is None:
        return [f"{head} is missing {CATALOG_PATH} or {FLAGS_PATH}"]

    try:
        base_layers = parse_layers_catalog(base_catalog_text) if base_catalog_text is not None else {}
        head_layers = parse_layers_catalog(head_catalog_text)
        base_flags = parse_collie_flags(base_flags_text) if base_flags_text is not None else {}
        head_flags = parse_collie_flags(head_flags_text)
    except (ValueError, tomllib.TOMLDecodeError) as error:
        return [str(error)]

    promote_layers: set[str] = set()
    exempt_reasons: list[str] = []
    commit_layers: set[str] = set()
    pr_commits, upstream_merges, collie_commits = _collect_pr_commits(
        repo_root, base_sha, head_sha, base_layers, head_layers
    )
    for commit in pr_commits:
        message = _git(repo_root, "show", "-s", "--format=%B", commit)
        promote_layers.update(_trailer_values(repo_root, message, "Promote"))
        exempt_reasons.extend(_trailer_values(repo_root, message, "Gating-Exempt"))
        commit_layers.update(_trailer_values(repo_root, message, "Layer"))

    # Rule 1: Newly added kind = "feature" entries must start in "beta", never directly "stable".
    for name, head_entry in head_layers.items():
        if not isinstance(head_entry, dict) or head_entry.get("kind") != "feature":
            continue
        old_entry = base_layers.get(name) if isinstance(base_layers.get(name), dict) else None
        if old_entry is None or old_entry.get("kind") != "feature":
            if head_entry.get("edition") != "beta":
                errors.append(
                    f"New feature layer '{name}' in {CATALOG_PATH} must start with edition = \"beta\" "
                    "and a BuildConfig.TRAILBLAZER_BETA flag"
                )

    # Rule 2: Beta -> Stable promotion requires layers.toml + CollieFlags.kt + Promote: <layer> together.
    promoted_in_catalog: set[str] = set()
    for name, head_entry in head_layers.items():
        if not isinstance(head_entry, dict) or head_entry.get("kind") != "feature":
            continue
        old_entry = base_layers.get(name) if isinstance(base_layers.get(name), dict) else None
        if old_entry and old_entry.get("edition") == "beta" and head_entry.get("edition") == "stable":
            promoted_in_catalog.add(name)
            flag = head_entry.get("flag") or old_entry.get("flag")
            if name not in promote_layers:
                errors.append(
                    f"Feature '{name}' changed edition beta -> stable without a 'Promote: {name}' commit trailer"
                )
            if flag and head_flags.get(flag) != "true":
                errors.append(
                    f"Feature '{name}' changed edition beta -> stable, but CollieFlags.{flag} is not true"
                )

    for flag_name, base_expr in base_flags.items():
        head_expr = head_flags.get(flag_name)
        if base_expr == "BuildConfig.TRAILBLAZER_BETA" and head_expr == "true":
            matching_layers = [
                layer_name
                for layer_name, entry in base_layers.items()
                if isinstance(entry, dict) and entry.get("kind") == "feature" and entry.get("flag") == flag_name
            ]
            for layer_name in matching_layers:
                if head_layers.get(layer_name, {}).get("edition") != "stable":
                    errors.append(
                        f"CollieFlags.{flag_name} was promoted to true without updating "
                        f"[layers.{layer_name}] edition = \"stable\" in {CATALOG_PATH}"
                    )
                if layer_name not in promote_layers:
                    errors.append(
                        f"CollieFlags.{flag_name} ({layer_name}) was promoted to true without a "
                        f"'Promote: {layer_name}' commit trailer"
                    )

    for declared in sorted(promote_layers):
        entry = head_layers.get(declared)
        if not isinstance(entry, dict) or entry.get("kind") != "feature":
            errors.append(f"'Promote: {declared}' does not name a feature layer in {CATALOG_PATH}")
        elif declared not in promoted_in_catalog:
            errors.append(
                f"'Promote: {declared}' trailer present without a beta -> stable transition in {CATALOG_PATH}"
            )

    errors.extend(
        _check_new_ui_leakage(
            repo_root,
            merge_base_sha,
            head_sha,
            upstream_merges,
            collie_commits,
            commit_layers,
            head_layers,
            exempt_reasons,
        )
    )
    return errors


def check_repo(repo_root: Path, *, base: str | None = None, head: str = "HEAD") -> list[str]:
    """Run static tree checks and, when base is given, commit/diff gating checks."""
    errors = check_catalog_and_tree(repo_root)
    if base is not None:
        errors.extend(check_git_history(repo_root, base, head))
    return errors


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo-root", type=Path, default=Path("."), help="repository root directory")
    parser.add_argument("--base", help="base revision for commit/diff promotion and UI leakage checks")
    parser.add_argument("--head", default="HEAD", help="head revision when --base is set (default: HEAD)")
    args = parser.parse_args(argv)

    repo_root = args.repo_root.resolve()
    errors = check_repo(repo_root, base=args.base, head=args.head)
    if errors:
        for error in errors:
            print(f"FAIL: {error}", file=sys.stderr)
        return 1
    scope = f"tree + range {args.base}..{args.head}" if args.base else "tree"
    print(f"PASS: TrailBlazer Beta feature gating ({scope})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
