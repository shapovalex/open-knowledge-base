const POLL_INTERVAL = 2000;
let pollTimer = null;

document.getElementById('index-btn').addEventListener('click', async () => {
  const path = document.getElementById('path-input').value.trim();
  const db   = document.getElementById('db-input').value.trim();
  const errEl = document.getElementById('error-msg');
  errEl.textContent = '';

  if (!path) {
    errEl.textContent = 'Please enter a directory path.';
    return;
  }

  const btn = document.getElementById('index-btn');
  btn.disabled = true;

  const body = { path };
  if (db) body.database = db;

  try {
    const res = await fetch('/api/indexing/java', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    });
    if (!res.ok) {
      const text = await res.text();
      errEl.textContent = `Error ${res.status}: ${text}`;
    } else {
      document.getElementById('path-input').value = '';
      document.getElementById('db-input').value = '';
      refreshTasks();
    }
  } catch (e) {
    errEl.textContent = 'Request failed: ' + e.message;
  } finally {
    btn.disabled = false;
  }
});

async function refreshTasks() {
  try {
    const res = await fetch('/api/tasks');
    if (!res.ok) return;
    const tasks = await res.json();
    renderTaskTable(tasks);

    const anyActive = tasks.some(t => t.status === 'PENDING' || t.status === 'RUNNING');
    if (anyActive) {
      clearTimeout(pollTimer);
      pollTimer = setTimeout(refreshTasks, POLL_INTERVAL);
    }
  } catch (_) {}
}

function renderTaskTable(tasks) {
  const container = document.getElementById('task-table-container');
  if (!tasks.length) {
    container.innerHTML = '<p class="no-tasks">No tasks yet.</p>';
    return;
  }

  const rows = tasks.map(t => {
    const errors = (t.errors || []).map(e =>
      `<div>• <strong>${escHtml(e.file)}</strong>: ${escHtml(e.message)}</div>`
    ).join('');
    const errorBlock = errors ? `<div class="errors">${errors}</div>` : '';
    return `
      <tr>
        <td>${escHtml(t.type)}</td>
        <td style="max-width:300px;word-break:break-all">${escHtml(t.path)}</td>
        <td><span class="status status-${t.status}">${t.status}</span></td>
        <td>${escHtml(t.database || 'neo4j')}</td>
        <td>${t.filesFound}</td>
        <td>${t.filesProcessed}</td>
        <td>${t.errors ? t.errors.length : 0}${errorBlock}</td>
      </tr>`;
  }).join('');

  container.innerHTML = `
    <table>
      <thead>
        <tr>
          <th>Type</th><th>Path</th><th>Status</th><th>Database</th>
          <th>Found</th><th>Processed</th><th>Errors</th>
        </tr>
      </thead>
      <tbody>${rows}</tbody>
    </table>`;
}

function escHtml(str) {
  return String(str ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

document.getElementById('clean-btn').addEventListener('click', async () => {
  const db  = document.getElementById('clean-db-input').value.trim() || 'neo4j';
  const msg = document.getElementById('clean-msg');
  msg.textContent = '';

  if (!confirm(`Delete all nodes and relationships in database "${db}"?`)) return;

  const btn = document.getElementById('clean-btn');
  btn.disabled = true;
  try {
    const res = await fetch(`/api/database/${encodeURIComponent(db)}`, { method: 'DELETE' });
    if (res.ok) {
      msg.style.color = '#155724';
      msg.textContent = `Database "${db}" cleaned.`;
    } else {
      msg.style.color = '#a00';
      msg.textContent = `Error ${res.status}`;
    }
  } catch (e) {
    msg.style.color = '#a00';
    msg.textContent = 'Request failed: ' + e.message;
  } finally {
    btn.disabled = false;
  }
});

// initial load
refreshTasks();
