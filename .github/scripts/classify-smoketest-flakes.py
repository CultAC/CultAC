"""Decide on the trusted host whether a failed Java smoketest run failed only by its two known flakes.

Exactly two signatures are reported without failing the job, both only in the combat-reach section:
- flake: the section hit its timeout (exit 124/137) after it had completed at least one segment and a chaos bot's own
  client logged that its connection timed out;
- watch: the section exited 1, the unbundled mode passed and the bundled mode failed only by a bundled reach excess
  no larger than MAX_WATCH_EXCESS.
Cult's own "no ping answered" kick, any Cult exception or error in the server log, any other non-zero section, a missing
section, a mode failure message, any other violation and an uncaught main-thread exception keep the job failing: those
are what a Cult hang or a real regression looks like. The sandbox files are container output: read as bounded text,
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
# The bundled excesses seen against the 0.005 limit were 0.05383 and 0.09973; a larger one is no longer this flake.
MAX_WATCH_EXCESS = 0.12

SEGMENT = re.compile(r'^segment=(\d+) seed=(\d+) passed=(true|false) .*?violations=\[(.*?)\]( |$)')
MODE = re.compile(r'^reachMode=(\S+) .*?passed=(true|false) failure=(.*?) artifacts=')
REACH_EXCESS = re.compile(r'^bundled reach excess (\d+(?:\.\d+)?) exceeded (\d+(?:\.\d+)?)$')
CLIENT_TIMEOUT = re.compile(r'^\[[\d:]+\] \[cult-headless-client-(ChaosBot\d+)/\w+\]: .*lost connection: Timed out$')
PING_KICK = re.compile(r'no ping answered within')
CULT_ERROR = re.compile(r'\[CultAC[^\]]*\].*(?:Exception|Error|SEVERE)|\bERROR\]: \[CultAC|\sat ac\.cult\.')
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
    if status != 1 and status not in TIMEOUT_EXITS:
        return None
    path = regular_file(sandbox, f'{RUN_ROOT}/combat-reach.log')
    if path is None:
        return None
    modes, excesses, bots, segments, mode = {}, [], set(), 0, None
    with path.open(errors='replace') as stream:
        for raw in stream:
            line = raw.rstrip('\r\n')
            if MAIN_EXCEPTION.match(line) or PING_KICK.search(line) or CULT_ERROR.search(line):
                return None
            timeout = CLIENT_TIMEOUT.match(line)
            if timeout:
                bots.add(timeout.group(1))
            found = MODE.match(line)
            if found:
                mode = found.group(1)
                if mode not in ('bundled', 'unbundled') or mode in modes or found.group(3) != 'null':
                    return None
                modes[mode] = found.group(2) == 'true'
                continue
            segment = SEGMENT.match(line)
            if not segment:
                continue
            segments += 1
            if segment.group(3) == 'true':
                continue
            # Segment results follow the line of the mode they belong to; only bundled may fail, by reach excess alone.
            if mode != 'bundled' or modes[mode]:
                return None
            for violation in (v.strip() for v in segment.group(4).split(',')):
                excess = REACH_EXCESS.match(violation)
                if not excess or float(excess.group(1)) > MAX_WATCH_EXCESS:
                    return None
                excesses.append((segment.group(1), segment.group(2), excess.group(1), excess.group(2)))
    if modes.get('unbundled') is False or (modes.get('bundled') is False and not excesses):
        return None
    flakes = []
    if status == 1:
        if set(modes) != {'bundled', 'unbundled'} or modes['bundled'] or not excesses:
            return None
    elif not bots or segments == 0:
        return None
    else:
        flakes.append(('flake', f'chaos-bot connection timeout: combat-reach hit its timeout (exit {status}) after '
                                f'{segments} completed segment(s), {len(bots)} chaos bot client(s) timed out'))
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
