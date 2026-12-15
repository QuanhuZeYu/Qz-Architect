#!/usr/bin/env node
// 只从已验证的提交发布，首次发布先上传到草稿；重跑只覆盖同名资产。
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync, writeFileSync } from 'node:fs';
import { basename } from 'node:path';
import { parseArgs } from 'node:util';

const { values } = parseArgs({
    options: {
        repo: { type: 'string' },
        tag: { type: 'string' },
        version: { type: 'string' },
        title: { type: 'string' },
        asset: { type: 'string', multiple: true },
        changelog: { type: 'string' },
        commit: { type: 'string' },
        'tag-object': { type: 'string' }
    }
});
const { repo, tag, version, title, asset: assets, changelog, commit } = values;
const tagObject = values['tag-object'];

function check(condition, message) {
    if (!condition) {
        throw new Error(message);
    }
}

function gh(args, allowMissing = false) {
    const result = spawnSync('gh', args, { encoding: 'utf8' });
    if (result.error) {
        throw result.error;
    }
    if (result.status !== 0) {
        if (allowMissing && /release not found|HTTP 404/i.test(result.stderr)) {
            return null;
        }
        throw new Error('gh 执行失败：' + result.stderr.trim());
    }
    return result.stdout.trim();
}

function verifyTag() {
    const ref = JSON.parse(gh(['api', `repos/${repo}/git/ref/tags/${tag}`]));
    check(ref.object.type === 'tag' && ref.object.sha === tagObject, '远端附注标签已变化');
    const annotated = JSON.parse(gh(['api', `repos/${repo}/git/tags/${tagObject}`]));
    check(annotated.object.type === 'commit' && annotated.object.sha === commit, '标签未直接指向构建提交');
}

const match = /^[0-9]+[.][0-9]+[.][0-9]+(?:-(alpha|beta|rc)[.-]?[0-9]+)?$/.exec(tag);
check(match && tag === version, '标签与构建版本不一致或格式无效');
check(repo && repo === process.env.GITHUB_REPOSITORY, '目标仓库与工作流不一致');
check(title && assets?.length, '缺少标题或发布资产');
check(/^[0-9a-f]{40}$/.test(commit) && /^[0-9a-f]{40}$/.test(tagObject), '缺少有效提交或附注标签对象');
check(changelog === `.changelogs/${tag}.md`, '说明文件与标签不一致');
const notes = readFileSync(changelog, 'utf8').trim();
check(notes, '发布说明为空');
const prerelease = Boolean(match[1]);
const run = `${process.env.GITHUB_SERVER_URL}/${repo}/actions/runs/${process.env.GITHUB_RUN_ID}/attempts/${process.env.GITHUB_RUN_ATTEMPT}`;
const evidence = 'release-evidence.md';
const hashes = assets.map(asset => {
    const bytes = readFileSync(asset);
    check(bytes.length, `资产为空：${asset}`);
    const sha256 = createHash('sha256').update(bytes).digest('hex');
    return `- ${basename(asset)}：<code>${sha256}</code>`;
});
const marker = `<!-- qz-release ${commit} ${tagObject} -->`;
writeFileSync(evidence, [
    notes,
    '',
    '<details>',
    '<summary>发布验证证据</summary>',
    '',
    `- [工作流运行](${run})`,
    `- 发布提交：<code>${commit}</code>`,
    `- 附注标签：<code>${tag}</code>（<code>${tagObject}</code>）`,
    `- 渠道：GitHub ${prerelease ? 'Pre-release' : 'Release'}，完整构建通过`,
    '- 资产 SHA-256：',
    ...hashes,
    '',
    '</details>',
    marker,
    ''
].join('\n'));

const common = [tag, '--repo', repo];
const body = ['--title', title, '--notes-file', evidence];
verifyTag();
const current = gh(['release', 'view', ...common, '--json', 'body,tagName'], true);
if (current === null) {
    gh(['release', 'create', ...common, '--verify-tag', '--target', commit, '--draft', '--latest=false',
        `--prerelease=${prerelease}`, ...body]);
} else {
    const release = JSON.parse(current);
    check(release.tagName === tag && release.body?.includes(marker), '既有 Release 未绑定到相同提交和附注标签');
}
gh(['release', 'upload', ...common, ...assets, '--clobber']);
verifyTag();
gh(['release', 'edit', ...common, ...body, '--draft=false',
    `--prerelease=${prerelease}`, `--latest=${!prerelease}`]);
console.log(`已发布 ${repo} ${tag}：${assets.map(asset => basename(asset)).join('、')}`);