import Anthropic from '@anthropic-ai/sdk';
import { betaZodOutputFormat } from '@anthropic-ai/sdk/helpers/beta/zod';
import { z } from 'zod';

const MODEL = 'claude-opus-5-5';
/** Shorter than the phone's 60-second wait, so the phone hears why it failed. */
const TIMEOUT_MS = 50_000;

const Reading = z.object({
  kind: z.enum(['label', 'plate', 'none']),
  name: z.string().describe('What the food is, in a few words.'),
  calories: z.number().describe('kcal. For a label, per serving.'),
  caloriesLow: z.number().describe('Low end of a realistic range. For a label, same as calories.'),
  caloriesHigh: z
    .number()
    .describe('High end of a realistic range. For a label, same as calories.'),
  proteinG: z.number().describe('Grams. For a label, per serving.'),
  servings: z.number().describe('Servings eaten, if a label and the note says. Otherwise 1.'),
  basis: z.string().describe('One or two short sentences: portions and ingredients assumed.'),
});
export type Meal = z.infer<typeof Reading>;
export type MealReading = {
  meal: Meal;
  usage: { model: string; inputTokens: number; outputTokens: number };
};
export type MealReader = {
  read(photo: Uint8Array, note: string, signal: AbortSignal): Promise<MealReading>;
};

/** The photo could not be read. The message is written for the person holding the phone. */
export class MealError extends Error {}

const SYSTEM = `You read photos of food for a personal calorie log.

- Nutrition label: set kind to "label" and copy the printed calories and protein per serving. Do not
  estimate what is printed. If the calories are not legible, set kind to "none" and say so in basis.
- Food or drink: set kind to "plate" and estimate everything in the photo that one person would be
  eating. Use plates, cutlery and hands for scale. Allow for cooking fat, sauces and dressings, which
  photos hide. Give a range wide enough to be honest about what you can't see.
- Anything else: set kind to "none", every number to 0, and say in basis what is missing.

The person may add a note, such as how it was cooked or how much they ate. Trust it over the photo.
For a plate, fold the amount eaten into the numbers. Give numbers only; no advice and no judgement
of the food.`;

/** Rounds to what the numbers can support, and keeps the range around the estimate. */
export function tidy(meal: Meal): Meal {
  const whole = (n: number) => (Number.isFinite(n) ? Math.max(0, Math.round(n)) : 0);
  const calories = whole(meal.calories);
  return {
    ...meal,
    calories,
    caloriesLow: Math.min(calories, whole(meal.caloriesLow)),
    caloriesHigh: Math.max(calories, whole(meal.caloriesHigh)),
    proteinG: whole(meal.proteinG),
    servings: Number.isFinite(meal.servings) && meal.servings > 0 ? meal.servings : 1,
  };
}

/** Sends a photo to Anthropic's API. Nothing about the food is stored or logged here. */
export function anthropicMeals(apiKey: string): MealReader {
  const client = new Anthropic({ apiKey, timeout: TIMEOUT_MS, maxRetries: 1 });
  return {
    async read(photo, note, signal) {
      const response = await client.beta.messages
        .parse(
          {
            model: MODEL,
            max_tokens: 8_000,
            // If a safety check declines a photo by mistake, another model gets a try.
            betas: ['server-side-fallback-2026-07-01'],
            fallbacks: 'default',
            system: SYSTEM,
            output_config: { effort: 'medium', format: betaZodOutputFormat(Reading) },
            messages: [
              {
                role: 'user',
                content: [
                  {
                    type: 'image',
                    source: {
                      type: 'base64',
                      media_type: 'image/jpeg',
                      data: Buffer.from(photo).toString('base64'),
                    },
                  },
                  { type: 'text', text: note ? `Note: ${note}` : 'No note.' },
                ],
              },
            ],
          },
          { signal: AbortSignal.any([signal, AbortSignal.timeout(TIMEOUT_MS)]) },
        )
        .catch((error: unknown) => {
          throw explain(error);
        });
      if (!response.parsed_output) throw new MealError("Claude couldn't read that photo.");
      return {
        meal: tidy(response.parsed_output),
        usage: {
          model: response.model,
          inputTokens: response.usage.input_tokens,
          outputTokens: response.usage.output_tokens,
        },
      };
    },
  };
}

function explain(error: unknown): unknown {
  if (error instanceof Anthropic.AuthenticationError) {
    return new MealError("Anthropic refused the hub's ANTHROPIC_API_KEY.");
  }
  if (error instanceof Anthropic.RateLimitError) {
    return new MealError('Anthropic says the limit is reached. Try again later.');
  }
  if (error instanceof Anthropic.APIUserAbortError) {
    return new MealError('Reading the photo took too long. Try again.');
  }
  if (error instanceof Anthropic.APIConnectionError) {
    return new MealError("The hub couldn't reach Anthropic. Is the internet up?");
  }
  if (error instanceof Anthropic.APIError) {
    // Such as an empty credit balance. The API's own words say which.
    console.error(`reading a meal failed: ${error.status} ${error.message}`);
    return new MealError(`Anthropic returned an error (${error.status}). The hub's log says why.`);
  }
  return error;
}
