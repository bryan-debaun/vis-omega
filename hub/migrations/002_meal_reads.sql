-- What each photo cost to read, and nothing about the food.
create table meal_reads (
  read_at       timestamptz not null default now(),
  model         text not null,
  input_tokens  integer not null,
  output_tokens integer not null
);
