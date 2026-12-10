import { playbackState, sessionState } from "./state";

export function displayedPosition(now: number){
  if (!sessionState.snapshot) return 0;
  if (playbackState.dragging) return playbackState.dragRatio * sessionState.snapshot.duration;
  if (playbackState.pendingSeek) return playbackState.pendingSeek.position;
  var rate = sessionState.snapshot.mvActive ? (Number(sessionState.snapshot.mvSpeed) || 1) : 1;
  var elapsed = sessionState.snapshot.advancing && sessionState.disconnects === 0 ? Math.min(2500, Math.max(0, now - playbackState.progressSnapshotAt)) * rate : 0;
  return Math.max(0, Math.min(sessionState.snapshot.duration || 0, (sessionState.snapshot.position || 0) + elapsed));
}
