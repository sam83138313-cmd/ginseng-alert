# 인삼밭 알림 (Android)

드론 방제사가 **다른 방제 앱을 쓰는 동안에도** 반경 안에 인삼밭·비닐하우스·등록 작물이 들어오면
화면 오른쪽 위 작은 원으로 알려주는 앱.

| 대상 | 출처 |
|---|---|
| 인삼밭 | 브이월드 항공사진 → ResNet18 판별 (테스트 정확도 97.7%, 재현율 100%) |
| 비닐하우스 | 팜맵 `시설` 분류 |
| 사용자 등록 | 내 화면에 바로 적용 · 공유 요청 시 관리자 승인 후 모든 사용자에게 적용 |

## 구조
- `OverlayService` – 포그라운드 위치 서비스 + `TYPE_APPLICATION_OVERLAY` 플로팅 원(드래그 가능, 누르면 상세)
- `MainActivity` – 위성지도(브이월드 WMTS, osmdroid), 권한 안내, 시연 모드, 등록·설정
- `Store` – 위험 필지(`assets/hazards.json`), 내 등록, 승인된 공유 캐시, 거리·방향 계산
- `Supa` – Supabase REST (공유 요청 / 승인 목록 / 내 요청 상태)
- `docs/index.html` – 관리자 승인 페이지 (GitHub Pages)
- `supabase.sql` – 테이블과 권한(RLS)

## 빌드
`main` 에 push 하면 GitHub Actions 가 APK 를 만들어 Release `latest` 에 올림.
설치 주소: `https://github.com/sam83138313-cmd/ginseng-alert/releases/download/latest/ginseng-alert.apk`

Repository secrets: `VWORLD_KEY`, `SUPABASE_URL`, `SUPABASE_KEY`(anon) — 없으면 OSM 지도 · 공유 기능 꺼짐 상태로 빌드됨.
