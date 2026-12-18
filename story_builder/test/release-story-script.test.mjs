import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

const script = join(dirname(fileURLToPath(import.meta.url)), '../../scripts/release-story.ps1');
const shell = process.platform === 'win32' ? 'powershell.exe' : 'pwsh';
const id = 'event-80646';
const version = '2026.12.18.1';
const labels = { jp: '第二節', cn: '第二节', tw: '第二節', en: 'Section 2' };
const chapter = {
  chapterId: id, contentVersion: version, dbSha256: 'a'.repeat(64), available: true,
  status: 'progressing', translatedThrough: labels,
};
const other = { ...chapter, chapterId: 'main-501', status: 'finished', translatedThrough: undefined };
const menu = (first = chapter, rest = [other]) => ({
  schemaVersion: 1, minimumAppVersion: '5.0.2', chapters: [first, ...rest],
});

// Stub every external process and HTTP request in the process that runs the real release script.
// The fixture never uses credentials, network access or the repository release tree.
const harness = String.raw`
param([string]$Script, [string]$Fixture, [string]$Mode)
$ErrorActionPreference = 'Stop'
function Record([string]$Message) { Add-Content -LiteralPath "$Fixture/calls" -Value $Message -Encoding ascii }
function FakeNode {
    Record "node $args"
    $global:LASTEXITCODE = 0
    if ($args -contains '--check' -and $Mode -eq 'bad-check') { $global:LASTEXITCODE = 1 }
    '{"ok":true,"version":"2026.12.18.1"}'
}
function FakeAws {
    Record "aws $args"
    $global:LASTEXITCODE = 0
    if ($args[1] -eq 'ls') { 'PRE 2026.12.17.1/'; 'PRE 2026.12.19.1/' }
    if ($args[1] -eq 'cp' -and $Mode -eq 'fail-gz' -and $args[3] -like '*.gz') { $global:LASTEXITCODE = 1 }
    if ($args[1] -eq 'cp' -and $args[3] -like '*/catalog.json') { $global:published = $true }
}
function Invoke-WebRequest {
    param($Uri, $Headers, $TimeoutSec, [switch]$UseBasicParsing)
    Record "read $Uri"
    if ($Mode -eq 'network-down') { throw 'CDN unavailable' }
    if ($Mode -eq 'race' -and $global:readBaseline) { throw 'CDN changed' }
    $global:readBaseline = $true
    $name = if ($Uri -match 'announcements.json') { 'story/latest/announcements.json' }
        elseif ($Uri -match 'event-80646/latest.json') { 'story/event-80646/latest.json' }
        elseif ($global:published) { 'after.json' } else { 'before.json' }
    $data = [IO.File]::ReadAllBytes("$Fixture/$name")
    @{ RawContentStream = [IO.MemoryStream]::new($data); Content = [Text.Encoding]::UTF8.GetString($data) }
}
function Invoke-RestMethod { throw 'Unexpected HTTP client' }
$options = @{ Output = $Fixture; BaseUrl = 'https://mock.invalid'; Node = 'FakeNode'; AwsCli = 'FakeAws';
    S3Uri = 's3://mock'; ChapterId = 'event-80646'; CloudFrontDistributionId = 'mock' }
if ($Mode -like 'staged*') {
    $options.UseStaged = $true
    if ($Mode -eq 'staged') { $options.Version = '2026.12.18.1' }
    if ($Mode -eq 'staged-meta') { $options.CatalogMetadataOnly = $true }
    if ($Mode -eq 'staged-board') { $options.CatalogOnly = $true }
}
elseif ($Mode -eq 'board') { $options.CatalogOnly = $true }
elseif ($Mode -in @('full','fail-gz','bad-post','skip','race')) { $options.SkipBuild = $true }
else { $options.CatalogMetadataOnly = $true }
if ($Mode -eq 'skip') { $options.SkipVerify = $true }
if ($Mode -in @('full','bad-post')) { $options.PruneOldReleases = $true }
if ($Mode -eq 'local') { $options.S3Uri = '' }
if ($Mode -eq 'ambiguous') { $options.CatalogOnly = $true }
if ($Mode -eq 'no-chapter') { $options.Remove('ChapterId') }
& $Script @options
`;

function run(t, mode, { before, after = menu(), error } = {}) {
  const dir = mkdtempSync(join(tmpdir(), 'story-PS-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const write = (name, data) => {
    mkdirSync(dirname(join(dir, name)), { recursive: true });
    writeFileSync(join(dir, name), typeof data === 'string' ? data : JSON.stringify(data));
  };
  const full = ['full', 'staged', 'fail-gz', 'bad-post', 'skip', 'race'].includes(mode);
  write('before.json', before ?? menu({ ...chapter, translatedThrough: undefined,
    ...(full && { contentVersion: '2026.12.17.1', dbSha256: 'b'.repeat(64) }) }));
  write('after.json', after);
  write('story/latest/catalog.json', menu());
  if (full) {
    for (const f of ['story.db', 'story.db.gz', 'story.db.sha256']) write(`story/${id}/releases/${version}/${f}`, 'fixture');
    write(`story/${id}/latest.json`, chapter);
  }
  if (mode.endsWith('board')) write('story/latest/announcements.json', { announcements: [] });
  write('harness.ps1', harness);
  write('calls', '');
  try {
    execFileSync(shell, ['-NoProfile', '-NonInteractive', '-File', join(dir, 'harness.ps1'), script, dir, mode],
      { stdio: 'pipe', timeout: 20000 });
    assert.ok(!error, 'expected failure: ' + mode);
  } catch (e) {
    if (e.code === 'ENOENT' && process.platform !== 'win32') return t.skip('PowerShell unavailable');
    if (!error || !e.stderr) throw e;
    assert.match(e.stderr.toString(), error);
  }
  const calls = readFileSync(join(dir, 'calls'), 'utf8');
  assert.doesNotMatch(calls, /--minimum-app-version/);
  if (!mode.endsWith('board')) assert.doesNotMatch(calls, /announcements/);
  if (error && !full) assert.doesNotMatch(calls, /aws /);
  return calls;
}

test('metadata refresh only uploads, invalidates and verifies the catalog', t => {
  const calls = run(t, 'metadata');
  if (!calls) return;
  assert.match(calls, /node .*event-80646 .*--catalog-metadata-only/);
  assert.match(calls, /--check[\s\S]*aws s3 cp .*story\/latest\/catalog.json/);
  assert.equal(calls.match(/aws s3 cp/g).length, 1);
  assert.match(calls, /--paths \/story\/latest\/catalog.json /);
  assert.doesNotMatch(calls, /aws s3 rm|build-story-db|\/story\/\*/);
});

test('explicit board mode uploads announcements first', t => {
  const calls = run(t, 'board', { before: menu() });
  if (calls) assert.match(calls, /--catalog-only[\s\S]*--check[\s\S]*aws s3 cp .*announcements.json[\s\S]*aws s3 cp .*catalog.json/);
});

test('metadata mode requires a single target and local runs never publish', t => {
  const calls = run(t, 'local');
  if (!calls) return;
  assert.doesNotMatch(calls, /aws |read /);
  assert.doesNotMatch(run(t, 'ambiguous', { error: /CatalogMetadataOnly/ }), /node /);
  assert.doesNotMatch(run(t, 'no-chapter', { error: /ChapterId/ }), /node /);
});

test('full chapter publication verifies before pruning only older releases', t => {
  const calls = run(t, 'full');
  if (!calls) return;
  assert.match(calls, /--check[\s\S]*story\.db [\s\S]*story\.db\.gz [\s\S]*story\.db\.sha256 [\s\S]*latest.json [\s\S]*catalog.json [\s\S]*read .*catalog.json/);
  assert.doesNotMatch(calls, /aws s3 rm .*2026\.12\.19/);
  assert.match(calls, /read .*catalog.json[\s\S]*aws s3 rm .*2026\.12\.17/);
});

test('failed local checks and live conflicts abort before any upload', t => {
  run(t, 'bad-check', { error: /check/i });
  run(t, 'rollback', { before: menu({ ...chapter, contentVersion: '2026.12.19.1' }), error: /version/i });
  run(t, 'conflict', { before: menu({ ...chapter, dbSha256: 'b'.repeat(64) }), error: /hash|sha/i });
  run(t, 'missing', { before: menu(chapter, [other, { ...other, chapterId: 'main-500' }]), error: /main-500/ });
  run(t, 'other-label', { before: menu(chapter, [{ ...other, status: 'progressing' }]), error: /main-501/ });
  run(t, 'unpublished', { before: menu(chapter, []), error: /main-501/ });
  run(t, 'network-down', { error: /unavailable/i });
  run(t, 'corrupt', { before: 'not json', error: /json/i });
});

test('upload or verification failure never prunes, including wrong locale on CDN', t => {
  const failed = run(t, 'fail-gz', { error: /upload/i });
  if (!failed) return;
  assert.doesNotMatch(failed, /aws s3 (?:rm|cp .*latest)/);
  const wrong = run(t, 'bad-post', {
    after: menu({ ...chapter, translatedThrough: { ...labels, tw: '第一節' } }), error: /mismatch/i,
  });
  assert.doesNotMatch(wrong, /aws s3 rm/);
  const race = run(t, 'race', { error: /changed/ });
  assert.doesNotMatch(race, /aws s3 (?:rm|cp .*catalog.json)/);
  assert.doesNotMatch(run(t, 'skip'), /aws s3 rm/);
});


test('publishing a staged pack, metadata or board never rebuilds or restamps it', t => {
  for (const mode of ['staged', 'staged-meta', 'staged-board']) {
    const calls = run(t, mode);
    if (!calls) return;
    assert.doesNotMatch(calls, /build-story-db|aws s3 rm/);
    assert.equal(calls.match(/^node /gm).length, 1);
    assert.match(calls, /--check[\s\S]*aws s3 cp/);
    if (mode === 'staged') assert.match(calls, /--version 2026\.12\.18\.1/);
  }
  assert.doesNotMatch(run(t, 'staged-missing', { error: /Version/ }), /node |aws /);
});
