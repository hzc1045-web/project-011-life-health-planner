#!/usr/bin/env python3
"""Verify that R8/ProGuard did not obfuscate or strip backup models and Room entities.

Checks:
1. Validates the R8 mapping.txt is non-empty and syntactically valid.
2. Ensures BackupPayload, all 18 Room *Entity classes, and BackupEnvelopeDto keep
   their original class names and serialized field names whenever present in mapping.txt.
3. When --apk is provided (or a sibling Gradle release APK exists next to mapping.txt),
   parses classes*.dex directly with the Python standard library to confirm all 20
   protected classes and their expected serialized fields exist verbatim in the APK.
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass, field
from pathlib import Path
import re
import struct
import sys
import zipfile


PROTECTED_MODELS: dict[str, tuple[str, ...]] = {
    "com.project011.lifehealthplanner.data.BackupPayload": (
        "version",
        "exportedAt",
        "profile",
        "healthRecords",
        "medications",
        "goals",
        "constraints",
        "plans",
        "planItems",
        "checkIns",
        "riskAlerts",
        "calendarLinks",
        "consentReceipts",
        "backupManifests",
    ),
    "com.project011.lifehealthplanner.data.local.UserProfileEntity": (
        "id",
        "displayName",
        "birthDate",
        "ageBand",
        "heightCm",
        "weightKg",
        "region",
        "emergencyNumber",
        "conditionsJson",
        "allergiesJson",
        "preferencesJson",
        "workSchedule",
        "sleepHours",
        "weeklyBudget",
        "timezone",
        "appLockEnabled",
        "onboardingComplete",
        "updatedAt",
    ),
    "com.project011.lifehealthplanner.data.local.HealthRecordEntity": (
        "id",
        "kind",
        "value",
        "unit",
        "observedAt",
        "source",
    ),
    "com.project011.lifehealthplanner.data.local.MedicationEntity": (
        "id",
        "name",
        "activeIngredient",
        "dose",
        "schedule",
        "contraindications",
        "createdAt",
    ),
    "com.project011.lifehealthplanner.data.local.LifeGoalEntity": (
        "id",
        "domain",
        "title",
        "target",
        "priority",
        "targetDate",
        "status",
        "createdAt",
    ),
    "com.project011.lifehealthplanner.data.local.ConstraintEntity": (
        "id",
        "kind",
        "details",
        "isHard",
        "createdAt",
    ),
    "com.project011.lifehealthplanner.data.local.PlanEntity": (
        "id",
        "title",
        "periodStart",
        "periodEnd",
        "status",
        "riskLevel",
        "riskMessage",
        "summary",
        "rationaleJson",
        "reviewQuestionsJson",
        "createdAt",
    ),
    "com.project011.lifehealthplanner.data.local.PlanItemEntity": (
        "id",
        "planId",
        "domain",
        "title",
        "description",
        "startAt",
        "endAt",
        "priority",
        "energy",
        "estimatedCost",
        "goalIdsJson",
        "reminderMinutesJson",
        "safetyTagsJson",
        "status",
        "commitmentId",
        "estimatedMinutes",
        "intensityLevel",
        "splittable",
        "minChunkMinutes",
        "setupCommuteMinutes",
        "recoveryMinutes",
        "isLocked",
        "postponeCount",
        "dependsOnJson",
        "version",
        "updatedAt",
    ),
    "com.project011.lifehealthplanner.data.local.CheckInEntity": (
        "id",
        "planItemId",
        "status",
        "difficulty",
        "energy",
        "note",
        "createdAt",
    ),
    "com.project011.lifehealthplanner.data.local.RiskAlertEntity": (
        "id",
        "level",
        "message",
        "source",
        "createdAt",
        "resolvedAt",
    ),
    "com.project011.lifehealthplanner.data.local.CalendarLinkEntity": (
        "planItemId",
        "eventId",
        "calendarId",
    ),
    "com.project011.lifehealthplanner.data.local.AiConsentReceiptEntity": (
        "id",
        "endpoint",
        "fieldSummaryJson",
        "createdAt",
    ),
    "com.project011.lifehealthplanner.data.local.BackupManifestEntity": (
        "id",
        "createdAt",
        "sha256",
        "serverReceiptId",
        "status",
    ),
    "com.project011.lifehealthplanner.data.local.CommitmentEntity": (
        "id",
        "goalId",
        "kind",
        "unit",
        "targetAmount",
        "minSessionMinutes",
        "periodKey",
        "timezone",
        "domain",
        "title",
        "priority",
        "splittable",
        "minChunkMinutes",
        "defaultDurationMinutes",
        "energyDemand",
        "intensityLevel",
        "deadlineAt",
        "status",
        "version",
        "changeReason",
        "createdAt",
        "updatedAt",
    ),
    "com.project011.lifehealthplanner.data.local.CompletionLedgerEntity": (
        "operationId",
        "planItemId",
        "commitmentId",
        "actionType",
        "actualMinutes",
        "isEstimated",
        "countsAsSession",
        "effectiveDate",
        "effectiveWeek",
        "originalCommitmentWeek",
        "deferralReason",
        "difficulty",
        "energy",
        "revokedByOperationId",
        "note",
        "createdAt",
    ),
    "com.project011.lifehealthplanner.data.local.RoutineBusyTemplateEntity": (
        "id",
        "dayOfWeekMask",
        "startMin",
        "endMin",
        "label",
        "enabled",
        "createdAt",
        "updatedAt",
    ),
    "com.project011.lifehealthplanner.data.local.AdHocBusyBlockEntity": (
        "id",
        "logicalDate",
        "startMin",
        "endMin",
        "label",
        "createdAt",
    ),
    "com.project011.lifehealthplanner.data.local.ActionReceiptEntity": (
        "operationId",
        "commandType",
        "targetId",
        "expectedVersion",
        "status",
        "reversePayloadJson",
        "createdAt",
    ),
    "com.project011.lifehealthplanner.data.local.SyncOutboxEntity": (
        "outboxId",
        "targetType",
        "planItemId",
        "itemVersion",
        "desiredAction",
        "syncStatus",
        "retryCount",
        "lastError",
        "updatedAt",
    ),
    "com.project011.lifehealthplanner.data.local.HealthRecordV2Entity": (
        "id",
        "kind",
        "measurementGroupId",
        "rawValue",
        "rawUnit",
        "canonicalValue",
        "canonicalUnit",
        "measurementContext",
        "granularity",
        "logicalDate",
        "observedStartAt",
        "observedEndAt",
        "recordedAt",
        "timezone",
        "source",
        "verificationState",
        "rawSourceExcerpt",
    ),
    "com.project011.lifehealthplanner.data.local.DailyReviewEntity": (
        "logicalDate",
        "overallEnergy",
        "regimeTag",
        "note",
        "createdAt",
        "updatedAt",
    ),
    "com.project011.lifehealthplanner.data.local.CalibrationStatEntity": (
        "statKey",
        "statType",
        "posteriorValue",
        "effectiveSampleSize",
        "censoredCount",
        "lastComputedAt",
        "isUserReset",
    ),
    "com.project011.lifehealthplanner.data.local.StepAnchorEntity": (
        "logicalDate",
        "bootCount",
        "baselineCounter",
        "accumulatedBeforeReboot",
        "lastCounter",
        "firstObservedAt",
        "lastObservedAt",
        "coverageStatus",
    ),
    "com.project011.lifehealthplanner.backup.LhpEncFileEnvelope": (
        "magic",
        "formatVersion",
        "createdAt",
        "kdf",
        "iterations",
        "cipher",
        "salt",
        "nonce",
        "ciphertext",
        "sha256",
    ),
    "com.project011.lifehealthplanner.backup.BackupPayloadV2": (
        "version",
        "exportedAt",
        "profile",
        "healthRecords",
        "healthRecordsV2",
        "medications",
        "goals",
        "constraints",
        "plans",
        "planItems",
        "checkIns",
        "riskAlerts",
        "commitments",
        "completionLedger",
        "routineBusyTemplates",
        "adHocBusyBlocks",
        "actionReceipts",
        "dailyReviews",
        "calibrationStats",
        "consentReceipts",
        "backupManifests",
    ),
    "com.project011.lifehealthplanner.data.remote.BackupEnvelopeDto": (
        "version",
        "createdAt",
        "salt",
        "nonce",
        "ciphertext",
        "sha256",
    ),
}

CLASS_LINE_RE = re.compile(r"^([^\s#]\S*)\s+->\s+(\S+):\s*$")
FIELD_LINE_RE = re.compile(r"^\s+(\S+)\s+([^\s(]+)\s+->\s+(\S+)\s*$")


@dataclass
class ClassMapping:
    original: str
    obfuscated: str
    fields: dict[str, str] = field(default_factory=dict)


@dataclass
class MappingSummary:
    total_classes: int = 0
    obfuscated_classes: int = 0
    protected_present: list[str] = field(default_factory=list)
    protected_omitted: list[str] = field(default_factory=list)
    errors: list[str] = field(default_factory=list)


def parse_mapping(mapping_path: Path) -> tuple[dict[str, ClassMapping], list[tuple[str, str, str, str]]]:
    """Parse an R8/ProGuard mapping.txt into class mappings and moved-field entries."""
    if not mapping_path.is_file():
        raise FileNotFoundError(f"Mapping file does not exist: {mapping_path}")

    raw_text = mapping_path.read_text(encoding="utf-8", errors="replace")
    if not raw_text.strip():
        raise ValueError(f"Mapping file is empty: {mapping_path}")

    classes: dict[str, ClassMapping] = {}
    moved_fields: list[tuple[str, str, str, str]] = []
    current: ClassMapping | None = None

    for line in raw_text.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue

        if not line[0].isspace():
            match = CLASS_LINE_RE.match(line)
            if match:
                orig_cls, obf_cls = match.group(1), match.group(2)
                current = ClassMapping(original=orig_cls, obfuscated=obf_cls)
                classes[orig_cls] = current
            else:
                current = None
            continue

        if current is None:
            continue

        # Method mappings contain parameter parentheses; fields never do.
        if "(" in line:
            continue

        field_match = FIELD_LINE_RE.match(line)
        if not field_match:
            continue

        raw_orig_field = field_match.group(2)
        obf_field = field_match.group(3)

        if "." in raw_orig_field:
            owner_cls, simple_field = raw_orig_field.rsplit(".", 1)
            moved_fields.append((owner_cls, simple_field, obf_field, current.original))
            if owner_cls == current.original:
                current.fields[simple_field] = obf_field
        else:
            current.fields[raw_orig_field] = obf_field

    return classes, moved_fields


def verify_mapping(mapping_path: Path) -> MappingSummary:
    classes, moved_fields = parse_mapping(mapping_path)
    summary = MappingSummary(
        total_classes=len(classes),
        obfuscated_classes=sum(1 for entry in classes.values() if entry.original != entry.obfuscated),
    )

    if summary.total_classes == 0:
        summary.errors.append(
            f"No R8/ProGuard class mappings found in {mapping_path}; mapping file appears invalid."
        )
        return summary

    for cls_name, expected_fields in PROTECTED_MODELS.items():
        entry = classes.get(cls_name)
        if entry is None:
            summary.protected_omitted.append(cls_name)
            continue

        summary.protected_present.append(cls_name)
        if entry.obfuscated != entry.original:
            summary.errors.append(
                f"Protected class obfuscated: {entry.original} -> {entry.obfuscated}"
            )

        expected_set = set(expected_fields)
        for field_name, obf_name in sorted(entry.fields.items()):
            if field_name in expected_set and obf_name != field_name:
                summary.errors.append(
                    f"Protected serialized field obfuscated: {cls_name}.{field_name} -> {obf_name}"
                )
            elif "$" not in field_name and obf_name != field_name:
                summary.errors.append(
                    f"Protected class field obfuscated: {cls_name}.{field_name} -> {obf_name}"
                )

    for owner_cls, simple_field, obf_field, target_cls in moved_fields:
        if owner_cls in PROTECTED_MODELS and (obf_field != simple_field or target_cls != owner_cls):
            summary.errors.append(
                f"Protected field relocated/obfuscated: {owner_cls}.{simple_field} -> {target_cls}.{obf_field}"
            )

    return summary


def _read_uleb128(data: bytes, offset: int) -> tuple[int, int]:
    result = 0
    shift = 0
    while True:
        byte = data[offset]
        offset += 1
        result |= (byte & 0x7F) << shift
        if (byte & 0x80) == 0:
            return result, offset
        shift += 7


def _descriptor_to_class_name(descriptor: str) -> str | None:
    if len(descriptor) >= 3 and descriptor[0] == "L" and descriptor[-1] == ";":
        return descriptor[1:-1].replace("/", ".")
    return None


def _parse_dex_classes(dex_bytes: bytes) -> dict[str, set[str]]:
    if len(dex_bytes) < 112 or not dex_bytes.startswith(b"dex\n"):
        raise ValueError("Invalid DEX file header")

    (
        string_ids_size,
        string_ids_off,
        type_ids_size,
        type_ids_off,
        _proto_ids_size,
        _proto_ids_off,
        field_ids_size,
        field_ids_off,
        _method_ids_size,
        _method_ids_off,
        class_defs_size,
        class_defs_off,
    ) = struct.unpack_from("<12I", dex_bytes, 56)

    strings: list[str] = []
    for i in range(string_ids_size):
        (str_data_off,) = struct.unpack_from("<I", dex_bytes, string_ids_off + i * 4)
        _, pos = _read_uleb128(dex_bytes, str_data_off)
        end = dex_bytes.index(0, pos)
        strings.append(dex_bytes[pos:end].decode("utf-8", errors="replace"))

    type_descriptors: list[str] = []
    for i in range(type_ids_size):
        (desc_idx,) = struct.unpack_from("<I", dex_bytes, type_ids_off + i * 4)
        type_descriptors.append(strings[desc_idx])

    field_names: list[str] = []
    for i in range(field_ids_size):
        _class_idx, _type_idx, name_idx = struct.unpack_from("<HHI", dex_bytes, field_ids_off + i * 8)
        field_names.append(strings[name_idx])

    defined_classes: dict[str, set[str]] = {}
    for i in range(class_defs_size):
        base = class_defs_off + i * 32
        class_idx = struct.unpack_from("<I", dex_bytes, base)[0]
        class_data_off = struct.unpack_from("<I", dex_bytes, base + 24)[0]
        cls_name = _descriptor_to_class_name(type_descriptors[class_idx])
        if cls_name is None:
            continue

        fields_set = defined_classes.setdefault(cls_name, set())
        if class_data_off == 0:
            continue

        pos = class_data_off
        static_fields_size, pos = _read_uleb128(dex_bytes, pos)
        instance_fields_size, pos = _read_uleb128(dex_bytes, pos)
        _direct_methods_size, pos = _read_uleb128(dex_bytes, pos)
        _virtual_methods_size, pos = _read_uleb128(dex_bytes, pos)

        field_idx = 0
        for _ in range(static_fields_size):
            diff, pos = _read_uleb128(dex_bytes, pos)
            _access_flags, pos = _read_uleb128(dex_bytes, pos)
            field_idx += diff
            fields_set.add(field_names[field_idx])

        field_idx = 0
        for _ in range(instance_fields_size):
            diff, pos = _read_uleb128(dex_bytes, pos)
            _access_flags, pos = _read_uleb128(dex_bytes, pos)
            field_idx += diff
            fields_set.add(field_names[field_idx])

    return defined_classes


def verify_apk_dex(apk_path: Path) -> tuple[int, int, list[str]]:
    """Verify all protected classes and expected fields exist verbatim in APK classes*.dex."""
    if not apk_path.is_file():
        return 0, 0, [f"APK file does not exist: {apk_path}"]

    all_classes: dict[str, set[str]] = {}
    dex_count = 0
    with zipfile.ZipFile(apk_path, "r") as zf:
        dex_entries = [name for name in zf.namelist() if re.fullmatch(r"classes\d*\.dex", name)]
        if not dex_entries:
            return 0, 0, [f"No classes*.dex entries found inside APK: {apk_path}"]
        dex_count = len(dex_entries)
        for dex_name in sorted(dex_entries):
            dex_classes = _parse_dex_classes(zf.read(dex_name))
            for cls_name, fields_set in dex_classes.items():
                all_classes.setdefault(cls_name, set()).update(fields_set)

    errors: list[str] = []
    verified_fields = 0
    for cls_name, expected_fields in PROTECTED_MODELS.items():
        actual_fields = all_classes.get(cls_name)
        if actual_fields is None:
            errors.append(f"Protected class missing from APK DEX: {cls_name}")
            continue
        missing_fields = [f for f in expected_fields if f not in actual_fields]
        if missing_fields:
            errors.append(
                f"Protected fields missing from APK DEX on {cls_name}: {', '.join(missing_fields)}"
            )
        else:
            verified_fields += len(expected_fields)

    return dex_count, verified_fields, errors


def detect_sibling_apk(mapping_path: Path) -> Path | None:
    """Locate app-<variant>.apk next to outputs/mapping/<variant>/mapping.txt if present."""
    resolved = mapping_path.resolve()
    variant_dir = resolved.parent
    mapping_dir = variant_dir.parent
    outputs_dir = mapping_dir.parent
    if mapping_dir.name == "mapping" and outputs_dir.name == "outputs":
        variant = variant_dir.name
        candidate = outputs_dir / "apk" / variant / f"app-{variant}.apk"
        if candidate.is_file():
            return candidate
    return None


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Verify R8 mapping.txt (and optional APK DEX) preserves backup & Room entity models."
    )
    parser.add_argument(
        "mapping_file",
        type=Path,
        help="Path to R8 mapping.txt (e.g., app/build/outputs/mapping/release/mapping.txt)",
    )
    parser.add_argument(
        "--apk",
        type=Path,
        default=None,
        help="Optional path to release APK to also verify classes*.dex directly.",
    )
    parser.add_argument(
        "--no-auto-apk",
        action="store_true",
        help="Do not automatically inspect a sibling APK next to mapping.txt.",
    )
    args = parser.parse_args(argv)

    try:
        mapping_summary = verify_mapping(args.mapping_file)
    except (OSError, ValueError) as exc:
        print(f"[FAIL] {exc}", file=sys.stderr)
        return 1

    all_errors = list(mapping_summary.errors)

    apk_path: Path | None = args.apk
    if apk_path is None and not args.no_auto_apk:
        apk_path = detect_sibling_apk(args.mapping_file)

    dex_summary_line = "APK DEX check: skipped (no --apk specified and no sibling APK found)"
    if apk_path is not None:
        try:
            dex_count, verified_fields, dex_errors = verify_apk_dex(apk_path)
            all_errors.extend(dex_errors)
            total_expected_fields = sum(len(fields) for fields in PROTECTED_MODELS.values())
            dex_summary_line = (
                f"APK DEX check: {apk_path} ({dex_count} dex file(s), "
                f"{verified_fields}/{total_expected_fields} expected fields verified across "
                f"{len(PROTECTED_MODELS)} protected classes)"
            )
        except (OSError, zipfile.BadZipFile, ValueError, struct.error) as exc:
            all_errors.append(f"Failed to inspect APK DEX ({apk_path}): {exc}")
            dex_summary_line = f"APK DEX check: FAILED ({apk_path})"

    print("=== R8 Backup & Room Entity Preservation Check ===")
    print(f"Mapping file: {args.mapping_file}")
    print(
        f"Mapping stats: {mapping_summary.total_classes} total classes "
        f"({mapping_summary.obfuscated_classes} renamed by R8)"
    )
    print(
        f"Protected models checked: {len(PROTECTED_MODELS)} "
        f"({len(mapping_summary.protected_present)} present in mapping.txt, "
        f"{len(mapping_summary.protected_omitted)} omitted/unmodified in mapping.txt)"
    )
    print(dex_summary_line)

    if all_errors:
        print(f"\n[FAIL] Found {len(all_errors)} R8 preservation violation(s):", file=sys.stderr)
        for err in all_errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    print(
        f"[PASS] All {len(PROTECTED_MODELS)} backup & Room entity classes "
        "and serialized fields are preserved."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
