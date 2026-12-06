# STRUM Android

왼손에 스마트폰을 들고 오른손을 대각선 위에서 아래로 한 번 쓸어내리는 스트럼을 감지한다. 화면에는 **스트럼 / 그 외**와 감지 횟수를 표시한다. LLAP ch1의 위상 변화에서 추정한 1D 이동량을 사용한다. Android Studio에서 이 `android/` 디렉터리를 열면 된다.

## 기타 연주 화면

STRUM의 기본 실행 화면은 가로 지판이다. 폰의 원래 위쪽을 가로 화면의 왼쪽에 둔다. 왼손으로 프렛을 누른 상태에서, 폰 오른쪽 끝 근처에서 오른손으로 대각선 위에서 아래로 한 번 쓸어내린다. 손을 떼면 개방현으로 돌아가고, 왼쪽의 줄별 원형 버튼은 뮤트를 토글한다. 같은 줄에 여러 프렛이 눌리면 높은 프렛을 사용한다.

왼쪽 슬라이더는 합성 기타 소리의 게인만 조절한다. 초음파 재생은 기존 S24+ 프로필을 사용하며 미디어 음량은 15로 둔다. 오른손을 잠시 치운 상태에서 초록색 불이 켜지면 감지가 준비된다. 기존 모델의 방향 전환 또는 0.5초 재감지 조건이 적용된다. 연주 화면은 마이크 신호를 실시간으로 처리하며 수집 파일은 만들지 않는다.

디버그 빌드에서 기존 연구용 수집 화면을 열 수 있다.

```bash
adb shell am start -n com.joongwon.strum/.MainActivity
```

Galaxy S24+의 기본 모델은 12필터 CNN을 120 epoch 학습하고, 필터 2개를 제거한 뒤 15 epoch 파인튜닝한 모델이다. 앱에 포함된 모델은 데이터 수집 당시의 ch1, 16 tones, CAMCORDER, 오른쪽 출력, 음량 15 설정에 맞춰져 있다. **학습 모델 가져오기**에서 지정한 모델은 앱에 포함된 모델보다 우선한다.

## Galaxy S24+에서 시작

1. Dolby Atmos를 끄고 폰을 왼손에 든다. 폰 하단이 대각선 위쪽 시작점을 향하게 잡고, 손가락이 하단 스피커와 마이크 구멍을 가리지 않게 한다.
2. **송수신 설정 보기 → S24+ 1D 설정 적용**을 누른다. ch1, 16 tones, CAMCORDER, 좌/우 녹음, 오른쪽 출력, 신호 크기 0.2를 쓴다. 기준 신호가 잡히는 음량을 찾고 수집과 감지에서 동일하게 유지한다.
3. **스트럼 감지 → 감지 시작**을 누르고 기준 신호가 잡힐 때까지 오른손을 치운다. 오른손이 대각선 위에서 아래로 갈 때 폰 하단에서 멀어지도록 배치한다. 초기 시범 규칙은 이 부호를 쓴다. 모델은 실제 스트럼에서 부호를 학습한다.

## 학습 데이터 수집

- **학습 데이터 수집 → 안내 수집 시작**을 누른다. 큰 그림을 보고 준비 카운트다운 동안 오른손을 시작점에 둔다. 카드가 파란 **지금**으로 바뀌면 그림 속 동작을 한 번 한다. 카드 아래에 이어서 할 동작이 표시된다. 한 회차는 48구간, 약 3분 40초다.
- 회차마다 위→아래 스트럼 24회와 그 외 24회를 섞는다. 그 외는 아래→위 빠른 복귀 8회, 정지 4회, 느린 하향 3회, 옆 움직임 3회, 폰 고쳐 잡기 3회, 화면 터치 3회다.
- 같은 음량과 송수신 설정으로 6회차 이상을 완료한다. 회차 사이에 폰을 내려뒀다가 다시 잡아 실제 사용에 가까운 편차를 포함한다. 6회차는 288개 안내 구간이다.
- **학습 회차 ZIP 내보내기**로 완료 회차를 묶는다. 안내 시각은 구간 라벨이다. 정확한 손동작 시작 시각과 실제 좌표는 별도로 측정해야 한다.

```bash
python3 tools/train_strum.py /path/to/STRUM-1D-training.zip --output /path/to/strum_model.json
```

학습 도구는 최근 회차 전체를 평가용으로 남긴다. 나머지 회차에서 약 107ms 창의 이동 방향, 순이동량, 방향 일관성, 재무장 임계값을 맞춘다. 평가 회차의 스트럼 F1과 오감지·누락을 시범 규칙과 비교한다. 결과를 확인한 뒤 **스트럼 감지 → 학습 모델 가져오기**에서 JSON을 선택한다. 모델은 수집 당시의 송수신 설정과 미디어 음량에서 실행한다. 대각선 방향과 옆 움직임의 1D 성분이 비슷한 경우에는 오감지가 생길 수 있으므로 평가 회차의 옆 움직임과 복귀 오감지를 확인한다.

앱을 벗어나면 녹음을 종료하고 저장한다. 기록은 앱 내부에 남고 Android 파일 선택기로 ZIP을 내보낼 수 있다.

```bash
python3 tools/inspect_session.py /path/to/unzipped-session
```

## 개발 환경

- Android Studio, Android SDK Platform 35
- JDK 17 이상 (Android Studio의 bundled JDK 사용 가능)
- Gradle 8.11.1, Android Gradle Plugin 8.9.1, Kotlin 2.0.21을 고정했다.
- 최소 Android 9 / API 28. 실제 오디오 실험은 실제 휴대폰에서 진행한다.
- 첫 버전은 Kotlin + Android 기본 UI + `AudioRecord`/`AudioTrack`을 사용한다. NDK 설치 없이 빌드하고 DSP를 JVM에서 검증할 수 있다. 추후 처리 시간이 부족할 때 순수 DSP 코어를 C++/Oboe로 옮기는 것을 고려한다. 낮은 지연 시간은 아직 보장하지 않는다.

```bash
./gradlew testDebugUnitTest assembleDebug lintDebug
```

빌드 결과: `app/build/outputs/apk/debug/app-debug.apk`.
SDK 경로는 Android Studio에서 자동 설정하거나, 추적하지 않는 `local.properties`에 `sdk.dir=...`로 지정한다.

## 데이터 형식 (schema v4, app v0.5.3)

| 파일 | 내용 |
|---|---|
| `audio.wav` | 수신 원본 interleaved PCM16, 실제 채널 수 유지 |
| `metadata.json` | 기기/빌드/입력 source/주파수/신호 크기/기하/알고리즘 설정/종료 상태 |
| `frames.csv` | WAV 기준 첫 sample-frame, 실제 frame 수, 수신 완료 시각, 하드웨어 AudioTimestamp, 처리 시간, RMS, 채널 유사도, 선택 채널의 1D 상대 이동량·변화량과 상태 |
| `baseband.csv` | 512-frame block마다 채널·주파수별 마지막 decimated I/Q, 정적/동적 벡터, power, 회귀 사용 여부, 경로 변화/거리/프로파일 coherence |
| `events.csv` | 수집 시작/종료/재보정 및 안내 strum_trial_start/strum_trial_end, 연주 strum_detected. 구간 종류는 note 열에 저장 |
| `imu.csv` | 가속도계(m/s²), 자이로(rad/s). 실제 SensorEvent 시각을 사용 |
| `calibration.csv` | 보정 상태 전환, 채널별 신호 에너지/프로파일 coherence/유효 톤 수/수락 여부/오프셋/실패 이유 |
| `devices.jsonl` | 주기적인 실제 오디오 route, active microphones, channel mapping, 출력 underrun 수 |

`frames.csv`의 `calibration_state`는 ACQUIRING / READY / REJECTED이다. READY는 현재 모드의 소프트웨어 기준 신호 검사를 통과했다는 뜻이며, 실제 LOS 경로나 마이크 분리를 입증하지 않는다. v1/v2 세션도 검사 도구로 읽을 수 있다. v3는 `duplicated_input`과 `absolute_calibrated`를 별도 기록한다. 마이크 위치가 없는 relative_only 모드에서는 배경 기준 신호만 보정하고 절대 거리 오프셋을 만들지 않는다.

`first_frame`은 채널을 묶은 WAV sample-frame 인덱스다. 초 단위 시각은 `first_frame / 48000`. 오디오/IMU/이벤트의 절대 시각은 CLOCK_BOOTTIME nanoseconds를 사용한다. `read_end_boottime_ns`는 앱이 입력을 받은 시각이며, 물리적 녹음 시각 그 자체가 아니다. 물리 시각은 AudioTimestamp의 `framePosition`과 `nanoTime`으로 연결한다. 빈 하드웨어 timestamp는 조회 불가를 뜻한다.

`baseband.csv`는 모든 3 kHz I/Q sample을 저장하는 형식이 아니라 block별 진단 snapshot이다. 전체 재처리는 원본 WAV와 설정을 사용한다. v3의 profile coherence는 `peak IDFT power / (sum tone magnitudes)^2`이다. v2의 `peak / (N * sum magnitude_squared)`는 주파수별 세기 차이가 크면 최댓값 자체가 판정 기준보다 작아지는 문제가 있었다. 과거 세션과 숫자를 직접 비교하지 않는다.

`metadata.complete=true`는 앱이 소프트웨어 queue overflow나 파일 오류 없이 정상 종료했다는 뜻이다. 하드웨어에서 sample 누락이 없었다는 증거는 아니며, `hardware_continuity_verified`는 false로 기록한다. 오류가 난 세션도 삭제하지 않고 가능한 데이터를 저장하며 complete=false로 구분한다.

## 코드

- `app/src/main/java/com/joongwon/strum/dsp/`에 LLAP 위상 처리와 검증용 기존 기하 코드가 있다.
- `app/src/main/java/com/joongwon/strum/play/`에 안내 수집, 분류, 모델 로딩가 있다.
- `tools/train_strum.py`는 같은 분류기를 수집 데이터로 맞추고 회차 보류 평가를 출력한다.
- `third_party/llap/`에 참고한 공개 코드 및 라이선스를 보관한다.

### INT8와 추론 시간 비교

```bash
python3 tools/quantize_strum_cnn.py strum_cnn.json /path/to/STRUM-1D-*.zip \
  --output strum_cnn_int8.json --benchmark-input windows.bin
```

INT8 변환은 학습 5회차에서 중간 활성값의 범위를 정한다. 6회차에는 두 모델에 같은 창과 감지 기준을 적용한다. 입력·가중치·ReLU 출력은 INT8이고, 합성곱과 마지막 층에서 정수로 누적한 뒤 마지막 점수는 부동소수점으로 변환한다. Android의 기존 JSON 가져오기에서 INT8 파일도 열 수 있다.

디버그 APK를 실제 기기에 설치하고, 아래 순서로 모델 추론 시간만 측정한다. 같은 평가 입력을 번갈아 계산하며 추론마다 타이머를 잰다. 두 모델 모두 8,000회 워밍업 후 10,000회 측정한다. 입력 수집, LLAP, 창 채우기, 화면 갱신, 모델 로딩 시간은 측정 범위 밖이다.

```bash
adb shell run-as com.joongwon.strum mkdir -p files/cnn_benchmark
adb shell -T "run-as com.joongwon.strum sh -c 'cat > files/cnn_benchmark/float.json'" < strum_cnn.json
adb shell -T "run-as com.joongwon.strum sh -c 'cat > files/cnn_benchmark/int8.json'" < strum_cnn_int8.json
adb shell -T "run-as com.joongwon.strum sh -c 'cat > files/cnn_benchmark/windows.bin'" < windows.bin
adb shell am instrument -w com.joongwon.strum/.debug.CnnBenchmarkInstrumentation
```

### 합성곱 필터 프루닝 비교

```bash
python3 tools/prune_strum_cnn.py strum_cnn.json /path/to/STRUM-1D-*.zip --output-dir pruning
```

학습 회차의 이벤트 F1을 기준으로 채널을 하나씩 제거한다. 각 채널의 필터와 편향 및 대응하는 마지막 층 가중치를 함께 뺀다. 남은 가중치 및 판정 기준은 원본 값을 사용한다. 12개 필터로 시작하므로 목표 비율에 가장 가까운 필터 개수로 맞춘다. 정확도는 원본과 같은 마지막 회차에서 평가한다.

위 벤치마크의 `float.json`을 원본으로 그대로 두고, 프루닝 모델은 `prune_20.json`, 해당 창은 `windows_prune_20.bin`처럼 넣는다. 20% 결과의 실행 명령은 아래와 같다. 다른 비율은 이름의 숫자를 바꾼다.

```bash
adb shell -T "run-as com.joongwon.strum sh -c 'cat > files/cnn_benchmark/prune_20.json'" < pruning/strum_cnn_pruned_20.json
adb shell -T "run-as com.joongwon.strum sh -c 'cat > files/cnn_benchmark/windows_prune_20.bin'" < pruning/windows_20.bin
adb shell am instrument -w -e variant prune_20 com.joongwon.strum/.debug.CnnBenchmarkInstrumentation
```

### 필터 수와 재감지 조건 비교

```bash
python3 tools/compare_strum_widths.py strum_cnn.json /path/to/STRUM-1D-*.zip --output-dir wider
python3 tools/prune_strum_cnn.py wider/strum_cnn_24_gated_tuned.json /path/to/STRUM-1D-*.zip --output-dir pruning24
python3 tools/prune_strum_cnn.py wider/strum_cnn_48_gated_tuned.json /path/to/STRUM-1D-*.zip --output-dir pruning48
```

재감지 조건을 포함한 모델에서는 직전 스트럼 이후 새 상향 움직임이 감지되거나 0.5초가 지나면 잠금이 풀린다. 상향 여부는 최근 10블록(약 107ms)의 유효 변화량을 합산해 판단하며, 최소 8블록이 유효하고 합계가 −1mm 이하여야 한다. 이전 CNN 피크가 남았을 때 재발생하지 않도록 점수도 기존 해제 기준 아래로 한 번 내려와야 한다. 이전 모델 파일은 그 모델의 기존 재감지 규칙을 사용한다.
