// Blood Aura demo clip spec 28 — Multi-Step OpenAI Agentic Planner & Undo Stack.
// Mounts the agent planner lab in the studio stage and drives a HIGH-risk
// spatial workflow through its full lifecycle:
//   frame 5  — select the "Privacy Blackout Shield" workflow preset
//   frame 15 — Step Next hits the HIGH-risk voice confirmation gate (nothing runs)
//   frame 25 — Confirm & Execute All dispatches all six chained protocol commands
//   frame 34 — Undo Entire Plan rolls the whole transaction back
// The camera glides between the plan header, the confirmation/controls dock and
// the executed pipeline so each state change stays framed inside 1280x720.

export default {
  id: '28-agentic-planner-undo',
  title: 'Multi-Step OpenAI Agentic Planner & Undo Stack',
  category: 'Voice & AI',
  summary: 'Chained spatial workflows with risk-tiered voice confirmation gates and full state rollback.',
  path: '/__studio.html?title=Agentic+Workflow+Planner',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 26,
  mountLab: {
    modulePath: './js/agent-planner-demo.js',
    exportName: 'mountAgentPlannerDemo',
    options: {},
  },
  setupScript: `
    const stage = document.getElementById('studio-stage');
    if (!stage) throw new Error('#studio-stage not found');
    if (document.fonts && document.fonts.ready) {
      try { await document.fonts.ready; } catch {}
    }
    const grid = stage.querySelector('.ap-grid');
    const planner = stage.querySelector('.ap-planner');
    const latency = stage.querySelector('.ap-latency');
    if (!grid || !planner) throw new Error('agent planner did not mount');
    // The planner's closing tag nests the latency card as a sibling of the
    // grid; reparent it into column two so the lab renders side by side.
    if (latency && latency.parentElement !== grid) grid.appendChild(latency);
    // Frame straight on the two lab cards without the marketing header above.
    const head = stage.querySelector('.ap-head');
    if (head) head.style.display = 'none';

    window.__apCam28 = { view: 'top' };
    window.__apAnchor28 = (view) => {
      const sc = window.scrollY || window.pageYOffset || 0;
      const top = (el, pad) => (el ? el.getBoundingClientRect().top + sc - pad : null);
      if (view === 'top') return top(planner, 12);
      if (view === 'actions') return top(stage.querySelector('.ap-controls'), 248);
      if (view === 'exec') return top(stage.querySelector('.ap-plan-meta'), 22);
      if (view === 'rollback') return top(stage.querySelector('.ap-log'), 336);
      return top(planner, 12);
    };
    window.scrollTo(0, Math.max(0, window.__apAnchor28('top')));
  `,
  stepScript: `async (t, frame, total) => {
    const stage = document.getElementById('studio-stage');
    if (!stage) return;
    const cam = window.__apCam28;
    if (!cam) return;
    // Every controller render rebuilds the lab markup and drops the latency
    // card out of the grid; put it back in column two before framing a shot.
    const repairLayout = () => {
      const grid = stage.querySelector('.ap-grid');
      const latency = stage.querySelector('.ap-latency');
      if (grid && latency && latency.parentElement !== grid) grid.appendChild(latency);
      const head = stage.querySelector('.ap-head');
      if (head) head.style.display = 'none';
    };
    const click = (selector) => {
      const el = stage.querySelector(selector);
      if (el && typeof el.click === 'function') el.click();
      repairLayout();
    };

    // Frame 5 — choose the HIGH-risk Privacy Blackout Shield workflow preset.
    if (frame === 5) {
      click('[data-ap-action="select-preset"][data-ap-preset="privacy_blackout_shield"]');
      cam.view = 'top';
    }

    // Frames 8–14 — glide from the preset picker down to the controls dock.
    if (frame === 8) cam.view = 'actions';

    // Frame 15 — Step Next arms the HIGH-risk confirmation gate (nothing dispatched).
    if (frame === 15) {
      click('[data-ap-action="step-next"]');
      cam.view = 'actions';
    }

    // Frame 25 — Confirm & Execute All dispatches all six chained protocol commands.
    if (frame === 25) {
      click('[data-ap-action="execute-all"]');
      cam.view = 'actions';
    }

    // Frames 28–33 — glide up to the executed pipeline (6/6 executed).
    if (frame === 28) cam.view = 'exec';

    // Frame 34 — Undo Entire Plan rolls the whole transaction back.
    if (frame === 34) {
      click('[data-ap-action="undo"]');
      cam.view = 'rollback';
    }

    repairLayout();

    // Exponential-eased camera: smooth, deterministic, re-anchors after re-renders.
    const target = window.__apAnchor28(cam.view);
    if (typeof target === 'number' && Number.isFinite(target)) {
      const cur = window.scrollY || window.pageYOffset || 0;
      const diff = target - cur;
      if (Math.abs(diff) > 0.5) {
        window.scrollTo(0, Math.max(0, cur + diff * 0.55));
      }
    }
  }`,
};
