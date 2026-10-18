import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';

const gate = readFileSync(
  new URL('../../../../scripts/dev/check-main-query1-unified-file-read.sh', import.meta.url),
  'utf8',
);

describe('MAIN-QUERY-1 isolated identity contract', () => {
  it('uses a run-scoped credential only inside the cloned candidate schema', () => {
    assert.doesNotMatch(gate, /ADMIN_PASSWORD="\$\{ADMIN_PASSWORD:-123456\}"/);
    assert.match(gate, /CANDIDATE_LOGIN_PASSWORD="\$\(openssl rand -hex 24\)"/);
    assert.match(gate, /CANDIDATE_LOGIN_USER="mainquery1\.login\./);
    assert.match(gate, /system_role\.code='SUPER_ADMIN'/);
    assert.match(gate, /member\.project_id=\$\{PROJECT_ID\}/);
    assert.match(gate, /password_hash='\{noop\}\$\{CANDIDATE_LOGIN_PASSWORD\}'/);
    assert.match(
      gate,
      /loginName\\\":\\\"\$\{CANDIDATE_LOGIN_USER\}.*password\\\":\\\"\$\{CANDIDATE_LOGIN_PASSWORD\}/,
    );
    assert.match(
      gate,
      /auth\/password-login[\s\S]*?-H "Origin: \$\{BASE_URL\}"[\s\S]*?CANDIDATE_LOGIN_USER/,
    );
    assert.match(gate, /CSRF_TOKEN=.*data\['csrfToken'\]/);
    assert.match(
      gate,
      /projects\/\$\{PROJECT_ID\}:enter[\s\S]*?-H "Origin: \$\{BASE_URL\}"[\s\S]*?-H "X-CSRF-Token: \$\{CSRF_TOKEN\}"/,
    );
    assert.doesNotMatch(gate, /X-Collaboration-Session|WORKSPACE_TOKEN/);
    assert.doesNotMatch(gate, /workspace token/i);
    assert.match(gate, /项目锁定会话跨项目读取被拒绝/);
    assert.match(gate, /项目锁定会话跨项目签票被拒绝/);
    assert.match(
      gate,
      /collab_post\(\)[\s\S]*?-b "\$\{COOKIE_JAR\}"[\s\S]*?-H "Origin: \$\{BASE_URL\}"[\s\S]*?-H "X-CSRF-Token: \$\{CSRF_TOKEN\}"/,
    );
    assert.match(gate, /collab_post[\s\S]*?preview-tickets/);
  });

  it('reports the selected candidate port instead of claiming a fixed port', () => {
    assert.doesNotMatch(gate, /pass "18184/);
    assert.doesNotMatch(gate, /fail "18184/);
    assert.match(gate, /候选端口 \$\{CANDIDATE_PORT\}/);
  });

  it('checks only the unified-file contract against this focused candidate', () => {
    assert.match(gate, /check:unified-file-generated/);
    assert.doesNotMatch(gate, /check:generated/);
  });

  it('enables access-ticket issuance only inside the isolated candidate', () => {
    assert.match(gate, /delivery\.collaboration\.asset-share-enabled=true/);
    assert.match(gate, /spring\.profiles\.active=candidate/);
    assert.match(gate, /INSERT INTO data_file_revisions/);
    assert.match(gate, /INSERT INTO data_file_revision_objects/);
    assert.match(gate, /SET current_revision_id=@object_revision_id/);
  });
});
