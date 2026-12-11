-- Add Dune: Part Three (second monitored movie). Idempotent.
alter table public.movie_state drop constraint if exists single_movie;
alter table public.movie_state drop constraint if exists known_movies;
alter table public.movie_state add constraint known_movies
  check (id in ('avengers-doomsday', 'dune-part-three'));

insert into public.movie_state (id, title, url)
values ('dune-part-three', 'Dune: Part Three', 'https://starcineplex.com/movies/dune-part-three')
on conflict (id) do nothing;
