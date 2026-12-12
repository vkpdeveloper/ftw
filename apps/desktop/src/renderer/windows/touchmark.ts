/**
 * A soft dot where the pointer presses the phone's screen, drawn at once, so
 * a click shows before the phone's own picture of it can come back. It
 * follows a drag and fades as the button comes up. [parent] is the screen's
 * box; points are in its CSS pixels, as shown.
 */
export class TouchMark {
  private readonly el: HTMLDivElement

  constructor(parent: HTMLElement) {
    this.el = document.createElement('div')
    this.el.className = 'mf-touch'
    this.el.setAttribute('aria-hidden', 'true')
    parent.appendChild(this.el)
  }

  down(x: number, y: number): void {
    this.at(x, y)
    this.el.dataset.state = 'down'
  }

  move(x: number, y: number): void {
    if (this.el.dataset.state === 'down') this.at(x, y)
  }

  up(): void {
    if (this.el.dataset.state === 'down') this.el.dataset.state = 'up'
  }

  remove(): void {
    this.el.remove()
  }

  private at(x: number, y: number): void {
    this.el.style.translate = `${Math.round(x)}px ${Math.round(y)}px`
  }
}
