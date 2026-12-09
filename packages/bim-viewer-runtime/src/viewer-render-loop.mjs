export class ViewerRenderLoop {
  constructor({ requestFrame, cancelFrame, update, render, onError }) {
    if (!requestFrame || !cancelFrame || !update || !render || !onError) {
      throw new Error('viewer render loop dependencies are required');
    }
    this.requestFrame = requestFrame;
    this.cancelFrame = cancelFrame;
    this.update = update;
    this.render = render;
    this.onError = onError;
    this.frameId = null;
    this.failed = false;
    this.disposed = false;
    this.suspended = false;
    this.renderWaiters = new Set();
    this.onFrame = () => {
      this.frameId = null;
      if (this.failed || this.disposed || this.suspended) return;
      try {
        const needsAnotherFrame = this.update() === true;
        const rendered=this.render()!==false;
        this.settleRenderWaiters(rendered);
        if (needsAnotherFrame) this.request();
      } catch (error) {
        this.failed = true;
        this.settleRenderWaiters(false);
        this.onError(error);
      }
    };
  }

  request() {
    if (this.failed || this.disposed || this.suspended || this.frameId !== null) return false;
    this.frameId = this.requestFrame(this.onFrame);
    return true;
  }

  afterNextRender() {
    if (this.failed || this.disposed || this.suspended) return Promise.resolve(false);
    return new Promise(resolve => { this.renderWaiters.add(resolve); this.request(); });
  }

  settleRenderWaiters(rendered) {
    const waiters = [...this.renderWaiters]; this.renderWaiters.clear();
    for (const resolve of waiters) resolve(rendered);
  }

  restart() {
    if (this.disposed) return false;
    this.failed = false;
    return this.request();
  }

  suspend() {
    this.suspended = true;
    return this.stop();
  }

  resume() {
    if (this.disposed) return false;
    this.suspended = false;
    return this.restart();
  }

  stop() {
    this.settleRenderWaiters(false);
    if (this.frameId === null) return false;
    this.cancelFrame(this.frameId);
    this.frameId = null;
    return true;
  }

  dispose() {
    if (this.disposed) return;
    this.stop();
    this.disposed = true;
  }
}
