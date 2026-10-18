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
    this.onFrame = () => {
      this.frameId = null;
      if (this.failed || this.disposed) return;
      try {
        const needsAnotherFrame = this.update() === true;
        this.render();
        if (needsAnotherFrame) this.request();
      } catch (error) {
        this.failed = true;
        this.onError(error);
      }
    };
  }

  request() {
    if (this.failed || this.disposed || this.frameId !== null) return false;
    this.frameId = this.requestFrame(this.onFrame);
    return true;
  }

  restart() {
    if (this.disposed) return false;
    this.failed = false;
    return this.request();
  }

  stop() {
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
