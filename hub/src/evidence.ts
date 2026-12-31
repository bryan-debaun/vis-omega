/** How well a tip is supported, for a healthy adult who trains for fun. */
export type Strength = 'strong' | 'some' | 'thin';
export type Source = { title: string; url: string; finding: string };

const pubmed = (id: number) => `https://pubmed.ncbi.nlm.nih.gov/${id}/`;
const pmc = (id: number) => `https://pmc.ncbi.nlm.nih.gov/articles/PMC${id}/`;

/**
 * The research behind the tips. Every one was opened and read before it was added, most of them as
 * an abstract. Say who was studied, so nobody takes nine trained men for everyone.
 */
export const SOURCES = {
  talkTest: {
    title: 'Woltmann and others, 2015',
    url: pubmed(25536539),
    finding:
      '16 active people ran for 30 minutes guided only by how well they could talk. That kept them at a sensible training intensity.',
  },
  perceivedEffort: {
    title: 'Scherr and others, 2013',
    url: pubmed(22615009),
    finding:
      'In 2,560 people, how hard exercise felt followed heart rate and lactate closely, whatever their age, sex or fitness. They used a scale from 6 to 20; the 1 to 10 here is a simpler version of it.',
  },
  mostlyEasy: {
    title: 'Rosenblat and others, 2025',
    url: pubmed(39888556),
    finding:
      'Across 13 studies with 348 athletes, no way of mixing easy and hard training clearly won. Recreational athletes may do best with mostly easy, some moderate and a little hard.',
  },
  easyRecreational: {
    title: 'Muñoz and others, 2014',
    url: pubmed(23752040),
    finding:
      '30 recreational runners trained for 10 weeks. Those doing more easy running took 5.0% off their 10k, the others 3.6%, a difference that could be chance.',
  },
  pacing: {
    title: 'Ramos-Campo and others, 2025',
    url: pubmed(41313565),
    finding:
      'In 24 time-trial studies with 302 athletes, no set pacing pattern beat choosing your own. A long slow start tended to hurt.',
  },
  ergPacing: {
    title: 'Boillet and others, 2022',
    url: 'https://www.frontiersin.org/articles/10.3389/fphys.2022.827875/full',
    finding:
      '13 trained rowers did 1,500 m on the erg three ways, in about the same time. Starting fast and fading felt hard sooner than an even pace or speeding up, and they liked it least. These were hard pieces, not easy ones.',
  },
  medalPacing: {
    title: 'Mentzoni and Losnegard, 2021',
    url: pmc(8728896),
    finding:
      'In 106 World and European rowing finals, the medal winners kept a more even pace than the other crews. It shows a link, not a cause.',
  },
  runSpike: {
    title: 'Frandsen and others, 2025',
    url: pmc(12421110),
    finding:
      'Among 5,205 runners, injuries were 64% more frequent after a run 10 to 30% longer than the longest of the last 30 days. It shows a link, not a cause.',
  },
  runBreathing: {
    title: 'Harbour and others, 2022',
    url: pmc(8967998),
    finding:
      'A review of breathing for runners. It suggests slower, deeper breathing on easy runs, and says few studies have tested any of it while running.',
  },
  incline: {
    title: 'Jones and Doust, 1996',
    url: pubmed(8887211),
    finding:
      'Nine trained men used as much oxygen on a flat treadmill as on the road at 6.5 and 7.4 mph. Only faster than that did a 1% incline match the road better. Slower speeds were not tested.',
  },
  warmUp: {
    title: 'Fradkin and others, 2010',
    url: pubmed(19996770),
    finding:
      'In 32 studies, warming up improved 79% of the performance measures, and there was little sign that it does harm.',
  },
  ergZones: {
    title: 'Concept2 marathon plan',
    url: 'https://www.concept2.com/training/plans/marathon-row-training-plan',
    finding:
      'Puts easy rowing 18 to 22 seconds slower than your 5k split, and threshold rowing 6 to 10 slower. This is coaching advice, not a study.',
  },
  ergBreathingTest: {
    title: 'Maclennan and others, 1994',
    url: pubmed(8007810),
    finding:
      '16 active men new to rowing used as much oxygen, and found it as hard, whether they breathed out on the drive, the other way around, or freely.',
  },
  ergBreathingHabit: {
    title: 'Siegmund and others, 1999',
    url: pubmed(10409580),
    finding:
      'In an all-out 2k, 8 of 11 varsity men breathed in time with the stroke, most often twice a stroke. It shows what they did, not whether it helped.',
  },
  ergBack: {
    title: 'Athy and others, 2023',
    url: pmc(9897042),
    finding:
      'Across 78 studies, long erg sessions, especially over 30 minutes, and earlier back pain were the risks named most. Most of the studies show a link, not a cause.',
  },
  soccerWarmUp: {
    title: 'Thorborg and others, 2017',
    url: pubmed(28087568),
    finding:
      'In 4 trials with amateur players, teams that did the FIFA 11+ regularly had 39% fewer injuries. That is over a season, not for one game.',
  },
  soccerRoutine: {
    title: 'Sadigursky and others, 2017',
    url: pmc(5704377),
    finding:
      '6 trials with 6,344 players found 30% fewer injuries. The routine is 8 minutes of running, 10 of strength and balance, and 2 of faster running, at least twice a week.',
  },
  carbs: {
    title: 'ACSM and others, 2016',
    url: pubmed(26917108),
    finding:
      'Recommends 30 to 60 g of carbohydrate an hour for endurance exercise of 1 to 2.5 hours. Written for performance, so an easy ride may need less.',
  },
  drinking: {
    title: 'Goulet and Hoffman, 2019',
    url: pubmed(30659500),
    finding:
      'In 7 studies with 82 people, drinking when thirsty worked as well as drinking to a plan for 1 to 2 hours of exercise.',
  },
} satisfies Record<string, Source>;

export type SourceId = keyof typeof SOURCES;
