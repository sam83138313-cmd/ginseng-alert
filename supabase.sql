-- 인삼밭 알림: 사용자 공유 등록 + 관리자 승인
-- Supabase 대시보드 → SQL Editor 에 통째로 붙여넣고 Run.

create table if not exists public.submissions (
  id          uuid primary key default gen_random_uuid(),
  created_at  timestamptz not null default now(),
  device_id   text not null,
  crop        text not null check (char_length(crop) between 1 and 40),
  memo        text check (char_length(memo) <= 200),
  lat         double precision not null check (lat between 33 and 39),
  lon         double precision not null check (lon between 124 and 132),
  radius      int not null default 30 check (radius between 5 and 500),
  status      text not null default 'pending' check (status in ('pending','approved','rejected')),
  reviewed_at timestamptz,
  reviewer    text
);

-- 관리자 이메일 목록 (Authentication 에서 만든 관리자 계정의 이메일을 넣음)
create table if not exists public.admins (
  email text primary key
);

alter table public.submissions enable row level security;
alter table public.admins enable row level security;

-- 앱(로그인 없음): 승인 대기 상태로만 새 요청 가능
drop policy if exists "app insert pending" on public.submissions;
create policy "app insert pending" on public.submissions
  for insert to anon, authenticated
  with check (status = 'pending' and reviewed_at is null and reviewer is null);

-- 앱: 목록 조회 (승인된 것 + 내 요청 상태 확인용)
drop policy if exists "read" on public.submissions;
create policy "read" on public.submissions
  for select to anon, authenticated
  using (true);

-- 관리자만 승인/반려
drop policy if exists "admin review" on public.submissions;
create policy "admin review" on public.submissions
  for update to authenticated
  using (exists (select 1 from public.admins a where a.email = auth.jwt() ->> 'email'))
  with check (exists (select 1 from public.admins a where a.email = auth.jwt() ->> 'email'));

-- 관리자 본인 확인용
drop policy if exists "admin self" on public.admins;
create policy "admin self" on public.admins
  for select to authenticated
  using (email = auth.jwt() ->> 'email');

-- 앱·관리자 페이지가 API 로 테이블에 접근할 수 있게 권한 부여
grant usage on schema public to anon, authenticated;
grant select, insert on public.submissions to anon, authenticated;
grant update on public.submissions to authenticated;
grant select on public.admins to authenticated;

-- ▼ 아래 이메일을 관리자 계정 이메일로 바꿔서 실행
-- insert into public.admins(email) values ('you@example.com');
