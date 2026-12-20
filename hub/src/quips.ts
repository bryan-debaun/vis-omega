import { type Config, type QuipTemplate, slots } from './config.ts';
import type { Status } from './status.ts';

export type Quip = { text: string; trackerId: string };
type Option = Quip & { template: string };

/** The finished line, or nothing if it is about a number we don't have yet. */
function fill(text: string, status?: Status): string | undefined {
  const words: Record<string, string> = {};
  if (status) {
    for (const [id, value] of Object.entries(status.values)) {
      words[id] = value.toLocaleString('en-US');
    }
    words.days = status.daysOff === 1 ? '1 day' : `${status.daysOff} days`;
    words.tracker = status.tracker.name.toLowerCase();
  }
  if (slots(text).some((s) => words[s] === undefined)) return undefined;
  return text.replace(/\{(\w+)\}/g, (_, s: string) => words[s] ?? '');
}

/** Picks lines about whatever is overdue, using every line before repeating one. */
export class Heckler {
  readonly #quips: () => Config['quips'];
  readonly #random: () => number;
  readonly #lastUsed = new Map<string, number>();
  #turn = 0;

  /** Takes a function, so lines added while the hub runs are used. */
  constructor(quips: () => Config['quips'], random: () => number = Math.random) {
    this.#quips = quips;
    this.#random = random;
  }

  pick(statuses: Status[], count: number, clean: boolean): Quip[] {
    const roasts = statuses
      .filter((s) => s.state === 'overdue')
      .flatMap((s) => this.#options(s.tracker.quips, clean, s));
    const options = roasts.length > 0 ? roasts : this.#options('praise', clean);
    const age = (o: Option) => this.#lastUsed.get(o.template) ?? 0;
    return Array.from({ length: count }, () => {
      const oldest = Math.min(...options.map(age));
      const fresh = options.filter((o) => age(o) === oldest);
      const { template, ...quip } = fresh[Math.floor(this.#random() * fresh.length)] as Option;
      this.#lastUsed.set(template, ++this.#turn);
      return quip;
    });
  }

  #options(set: string | undefined, clean: boolean, status?: Status): Option[] {
    const lines: QuipTemplate[] = set === undefined ? [] : (this.#quips()[set] ?? []);
    return lines
      .filter((q) => !(clean && q.swears))
      .flatMap(({ text: template }) => {
        const text = fill(template, status);
        return text === undefined ? [] : [{ text, template, trackerId: status?.tracker.id ?? '' }];
      });
  }
}
