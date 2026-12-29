import test from 'node:test';
import assert from 'node:assert/strict';
import { SpatialWorld } from '../site/js/world.js';

function fresh() {
  return new SpatialWorld({ seed: true, listeners: [] });
}

test('parked panels stay parked and in place across focus, duplicate open, arrange, recenter and world launch', () => {
  const world = fresh();
  const discord = world.windows.find((win) => win.appId === 'discord');
  world.parkWindow(discord.id);
  const parkedSpot = { x: discord.x, y: discord.y, z: discord.z, w: discord.w, h: discord.h };

  const actions = [
    () => world.execute('focus_window', { titleMatch: 'YouTube' }),
    () => world.execute('open_app', { target: 'spotify' }),
    () => world.execute('open_app', { target: 'spotify' }),
    () => world.execute('arrange_workspace', { layout: 'tiered_wall' }),
    () => world.execute('recenter_space', {}),
    () => world.execute('launch_blood_xr_world', { worldId: 'blood-hunt' }),
  ];

  for (const run of actions) {
    const result = run();
    assert.equal(result.ok, true, result.message);
    assert.equal(discord.parked, true, `${result.name} must not unpark a parked panel`);
    assert.deepEqual(
      { x: discord.x, y: discord.y, z: discord.z, w: discord.w, h: discord.h },
      parkedSpot,
      `${result.name} must not move a parked panel`,
    );
  }

  // Explicitly focusing a parked panel still restores it from the dock.
  const restored = world.execute('focus_window', { windowId: discord.id });
  assert.equal(restored.ok, true);
  assert.equal(discord.parked, false);
  assert.equal(world.focusId, discord.id);
});

test('closing the focused panel never hands focus to a parked or duplicate parked panel', () => {
  // Command path: the next active panel wins over a parked panel later in the array.
  const viaCommand = fresh();
  const commandDiscord = viaCommand.windows.find((win) => win.appId === 'discord');
  const commandBloodhunt = viaCommand.windows.find((win) => win.appId === 'bloodhunt');
  viaCommand.parkWindow(commandDiscord.id); // focus -> bloodhunt
  viaCommand.parkWindow(commandBloodhunt.id); // focus -> youtube
  viaCommand.execute('focus_window', { titleMatch: 'Discord' }); // restore discord and focus it
  viaCommand.parkWindow(commandBloodhunt.id); // keep bloodhunt parked, focus discord
  const commandYouTube = viaCommand.windows.find((win) => win.appId === 'youtube');
  assert.equal(viaCommand.focusId, commandDiscord.id);

  const closed = viaCommand.execute('close_app', {});
  assert.equal(closed.ok, true);
  assert.equal(viaCommand.focusId, commandYouTube.id, 'focus skips the parked bloodhunt panel');

  // Command path: closing the only active panel leaves no focus when only parked panels remain.
  const noneActive = fresh();
  const noneYoutube = noneActive.windows.find((win) => win.appId === 'youtube');
  noneActive.parkWindow(noneActive.windows.find((win) => win.appId === 'discord').id);
  noneActive.parkWindow(noneActive.windows.find((win) => win.appId === 'bloodhunt').id);
  noneActive.execute('focus_window', { windowId: noneYoutube.id });
  noneActive.parkWindow(noneActive.windows.find((win) => win.appId === 'discord').id);
  noneActive.parkWindow(noneActive.windows.find((win) => win.appId === 'bloodhunt').id);
  assert.equal(noneActive.windows.filter((win) => !win.parked).length, 1);
  assert.equal(noneActive.execute('close_app', {}).ok, true);
  assert.equal(noneActive.focusId, null, 'closing the last active panel leaves focus empty');

  // Direct manipulation path: closeWindow also skips parked panels.
  const direct = fresh();
  const directDiscord = direct.windows.find((win) => win.appId === 'discord');
  const directBloodhunt = direct.windows.find((win) => win.appId === 'bloodhunt');
  direct.parkWindow(direct.windows.find((win) => win.appId === 'youtube').id); // focus discord
  direct.parkWindow(directBloodhunt.id);
  direct.closeWindow(directDiscord.id);
  assert.equal(direct.focusId, null);
});

test('restoring a saved workspace preserves parked panels but never restores focus onto one', () => {
  const world = fresh();
  const youtube = world.windows.find((win) => win.appId === 'youtube');
  const discord = world.windows.find((win) => win.appId === 'discord');
  world.parkWindow(discord.id);
  world.execute('save_workspace_snapshot', { name: 'Desk' });

  world.execute('close_app', { closeAll: true });
  const loaded = world.execute('load_workspace_snapshot', { name: 'Desk' });
  assert.equal(loaded.ok, true);
  assert.equal(world.focusId, youtube.id);
  assert.equal(world.windows.find((win) => win.appId === 'discord').parked, true);
  assert.equal(world.windows.find((win) => win.appId === 'discord').pinned, false);

  // If every saved panel was parked, the restored focus is empty rather than pointing at a docked panel.
  const allParked = fresh();
  for (const win of [...allParked.windows]) allParked.parkWindow(win.id);
  assert.equal(allParked.focusId, null);
  allParked.execute('save_workspace_snapshot', { name: 'Dock Only' });
  const restoredAllParked = allParked.execute('load_workspace_snapshot', { name: 'Dock Only' });
  assert.equal(restoredAllParked.ok, true);
  assert.equal(allParked.focusId, null);
  assert.equal(allParked.windows.every((win) => win.parked), true);

  // Defensive restore: a saved focus id pointing at a parked panel falls back to an active panel.
  const staleFocus = fresh();
  const staleDiscord = staleFocus.windows.find((win) => win.appId === 'discord');
  staleFocus.parkWindow(staleDiscord.id);
  staleFocus.setFocus(staleDiscord.id);
  staleFocus.execute('save_workspace_snapshot', { name: 'Stale Focus' });
  staleFocus.closeWindow(staleDiscord.id);
  staleFocus.execute('load_workspace_snapshot', { name: 'Stale Focus' });
  assert.notEqual(staleFocus.focusId, staleDiscord.id);
  assert.equal(staleFocus.windows.find((win) => win.id === staleFocus.focusId)?.parked, false);
});
