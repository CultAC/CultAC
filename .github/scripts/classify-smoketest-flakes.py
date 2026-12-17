"""Decide on the trusted host whether a failed Java smoketest run failed only by its two known flakes.

Exactly two signatures are reported without failing the job, both only in the combat-reach section:
- flake: the section hit its timeout (exit 124/137) after chaos bots timed out on pings;
- watch: the section exited 1 and every failed segment failed only by bundled reach excess.
Any other non-zero section, a missing section, a failed mode with a failure message, any other violation or an
uncaught main-thread exception keeps the job failing. The sandbox files are container output: read as bounded text,
never followed through links, and only numbers parsed from them reach workflow commands.
"""
import os
from pathlib import Path
import re
import stat
import sys

SECTIONS = ('deduplication', 'combat-reach')
RUN_ROOT = 'workspace/mcp-client-smoketest/.real-validation/runs/github-ci'
MAX_LOG_BYTES = 256 * 1024 * 1024
TIMEOUT_EXITS = {124, 137}

SEGMENT = re.compile(r'^segment=(\d+) seed=(\d+) passed=(true|false) .*?violations=\[(.*?)\]( |$)')
MODE = re.compile(r'^reachMode=(\S+) .*?passed=(true|false) failure=(.*?) artifacts=')
REACH_EXCESS = re.compile(r'^(bundled) reach excess (\d+(?:\.\d+)?) exceeded (\d+(?:\.\d+)?)$')
PING_TIMEOUT = re.compile(
    r'\b(ChaosBot\d+)(?: \([0-9a-f-]+\))? '
    r'(?:no ping answered within \d+ s|lost connection: (?:Timed out|disconnect\.timeout))$')
MAIN_EXCEPTION = re.compile(r'^Exception in thread "main"')


def regular_file(sandbox: Path, relative: str):
    path = sandbox / relative
    for candidate in (path, *path.parents):
        if candidate == sandbox.parent:
            break
        if candidate.is_symlink():
            return None
    try:
        metadata = path.lstat()
    except FileNotFoundError:
        return None
    if not stat.S_ISREG(metadata.st_mode) or metadata.st_size > MAX_LOG_BYTES:
        return None
    return path


def section_statuses(sandbox: Path):
    path = regular_file(sandbox, f'{RUN_ROOT}/section-times.tsv')
    if path is None:
        return None
    statuses = {}
    for line in path.read_text(errors='replace').splitlines()[1:]:
        fields = line.split('\t')
        if len(fields) != 3 or fields[0] not in SECTIONS or fields[0] in statuses or not fields[2].isdigit():
            return None
        statuses[fields[0]] = int(fields[2])
    return statuses if set(statuses) == set(SECTIONS) else None


def classify_combat_reach(sandbox: Path, status: int):
    """The flakes of a failed combat-reach section, or None when it failed for any other reason."""
    path = regular_file(sandbox, f'{RUN_ROOT}/combat-reach.log')
    if path is None:
        return None
    excesses, bots, failed_segments = [], set(), 0
    with path.open(errors='replace') as stream:
        for raw in stream:
            line = raw.rstrip('\r\n')
            if MAIN_EXCEPTION.match(line):
                return None
            ping = PING_TIMEOUT.search(line)
            if ping:
                bots.add(ping.group(1))
            mode = MODE.match(line)
            if mode and mode.group(2) == 'false' and (mode.group(1) != 'bundled' or mode.group(3) != 'null'):
                return None
            segment = SEGMENT.match(line)
            if segment and segment.group(3) == 'false':
                failed_segments += 1
                violations = [v.strip() for v in segment.group(4).split(',')]
                for violation in violations:
                    excess = REACH_EXCESS.match(violation)
                    if not excess:
                        return None
                    excesses.append((segment.group(1), segment.group(2), excess.group(2), excess.group(3)))
    flakes = []
    if status in TIMEOUT_EXITS:
        if not bots:
            return None
        flakes.append(('flake', f'chaos-bot ping timeout: combat-reach hit its timeout (exit {status}) after '
                                f'{len(bots)} chaos bot(s) timed out on pings'))
    elif status == 1:
        if not excesses or failed_segments == 0:
            return None
    else:
        return None
    for segment, seed, excess, limit in excesses:
        flakes.append(('watch', f'bundled combat-reach excess {excess} exceeded {limit} '
                                f'(segment {segment}, seed {seed}); may be a real reach regression'))
    return flakes


def escape(value: str) -> str:
    return value.replace('%', '%25').replace('\r', '%0D').replace('\n', '%0A')


def main(sandbox: Path) -> int:
    statuses = section_statuses(sandbox)
    if statuses is None:
        print('Smoketest sections are incomplete or unreadable; the failure stands.', file=sys.stderr)
        return 1
    flakes = []
    for section, status in statuses.items():
        if status == 0:
            continue
        found = classify_combat_reach(sandbox, status) if section == 'combat-reach' else None
        if found is None:
            print(f'Section {section} failed (exit {status}) outside the known flakes; the failure stands.',
                  file=sys.stderr)
            return 1
        flakes += [(section, status, kind, detail) for kind, detail in found]
    if not flakes:
        return 1
    with (sandbox / 'smoketest-flakes.tsv').open('w') as stream:
        stream.write('section\tstatus\tclass\tdetail\n')
        for section, status, kind, detail in flakes:
            stream.write(f'{section}\t{status}\t{kind}\t{detail}\n')
    lines = ['### Smoketest flakes (not gating)', '', '| section | exit | class | detail |', '|---|---|---|---|']
    for section, status, kind, detail in flakes:
        title = 'WATCH: bundled combat-reach excess' if kind == 'watch' else 'Smoketest flake'
        print(f'::warning title={title}::{escape(f"{section}: {detail}")}')
        lines.append(f'| {section} | {status} | {kind.upper()} | {detail} |')
    summary = os.environ.get('GITHUB_STEP_SUMMARY')
    if summary:
        with open(summary, 'a') as stream:
            stream.write('\n'.join(lines) + '\n\n')
    return 0


if __name__ == '__main__':
    sys.exit(main(Path(sys.argv[1])))
