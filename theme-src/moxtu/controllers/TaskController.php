<?php

namespace Themes\Moxtu\Controllers;

use App\Models\User;
use App\Models\Photo;
use App\UserStatus;
use Illuminate\Http\Request;
use Illuminate\Support\Carbon;
use Illuminate\Support\Facades\DB;

class TaskController extends MoxtuController
{
    public function access(Request $request)
    {
        $user = $this->authenticatedUser($request);

        return $this->success([
            'is_admin' => $user?->is_admin === true,
            'eligible' => $user !== null && $this->isEligible($user),
        ]);
    }

    protected function eligible(Request $request)
    {
        $user = $this->authenticatedUser($request);
        abort_unless($user && $this->isEligible($user), 403, '当前用户没有任务资格');

        return $user;
    }

    protected function lockEligible(User $user): void
    {
        $current = User::query()->whereKey($user->id)->lockForUpdate()->first();
        abort_unless($current?->status === UserStatus::Normal && $this->isEligible($current), 403, '当前用户没有任务资格');
    }

    protected function checkTaskWindow(object $task): void
    {
        $time = now();
        abort_unless($task->enabled && !$task->deleted_at, 409, '任务已停用');
        abort_if($task->active_from && Carbon::parse($task->active_from)->gt($time), 409, '任务尚未开始');
        abort_if($task->active_until && Carbon::parse($task->active_until)->lte($time), 409, '任务已经结束');
    }

    protected function checkTask(object $task, User $user): void
    {
        $this->checkTaskWindow($task);
        $completed = DB::table('moxtu_task_claims')->where('task_id', $task->id)
            ->where('user_id', $user->id)->where('status', 'completed')->count();
        abort_if($task->max_claims > 0 && $completed >= $task->max_claims, 409, '任务领取次数已用完');
    }

    protected function available(User $user, ?int $id = null)
    {
        $now = now();
        $claims = DB::table('moxtu_task_claims')->where('user_id', $user->id)
            ->when($id !== null, fn ($query) => $query->where('task_id', $id));
        $counts = (clone $claims)->where('status', 'completed')->groupBy('task_id')
            ->selectRaw('task_id, count(*) as total')->pluck('total', 'task_id');
        $periods = array_map(fn ($period) => $this->periodKey($period, $now), ['once', 'daily', 'weekly', 'monthly']);
        $current = $claims->whereIn('period_key', $periods)->get(['task_id', 'period_key', 'status'])
            ->keyBy(fn ($claim) => $claim->task_id.':'.$claim->period_key);
        $today = Carbon::now('Asia/Shanghai')->toDateString();
        $checkins = DB::table('moxtu_task_checkins as current')
            ->select('current.task_id', 'current.checkin_date', 'current.streak_days')
            ->where('current.user_id', $user->id)
            ->whereIn('current.task_id', $this->validTaskQuery()->select('id'))
            ->whereRaw('current.id = (SELECT latest.id FROM moxtu_task_checkins AS latest
                WHERE latest.task_id = current.task_id AND latest.user_id = current.user_id
                ORDER BY latest.checkin_date DESC LIMIT 1)')
            ->get()->keyBy('task_id');
        $tasks = $this->validTaskQuery()->when($id !== null, fn ($query) => $query->where('id', $id))
            ->orderBy('sort')->orderBy('id')->get();
        return $tasks->map(function ($task) use ($counts, $current, $checkins, $now, $today) {
            $count = $counts->get($task->id, 0);
            $claim = $current->get($task->id.':'.$this->periodKey($task->period, $now));
            if (($task->type !== 'checkin' && $claim?->status === 'completed')
                || ($task->max_claims && $count >= $task->max_claims)) {
                return null;
            }
            $payload = $this->taskPayload($task);
            $payload['claim_status'] = $claim?->status;
            $payload['claims_remaining'] = $task->max_claims > 0 ? $task->max_claims - $count : null;
            if ($task->type === 'checkin') {
                $last = $checkins->get($task->id);
                $target = (int) ($payload['validator_config']['streak_days'] ?? 0);
                $date = $last?->checkin_date;
                $yesterday = Carbon::parse($today, 'Asia/Shanghai')->subDay()->toDateString();
                $isToday = $date === $today;
                $isYesterday = $date === $yesterday;
                $currentStreak = ($isToday || ($isYesterday && $last->streak_days < $target))
                    ? (int) $last->streak_days : 0;
                $payload['checkin_today'] = $isToday;
                $payload['streak_days'] = $currentStreak;
                $payload['streak_target'] = $target;
                $payload['validator_config']['current_streak'] = $currentStreak;
                $payload['validator_config']['checked_in_today'] = $isToday;
            }
            return $payload;
        })->filter()->values();
    }

    public function index(Request $request)
    {
        return $this->success($this->available($this->eligible($request)));
    }

    public function show(Request $request, int $id)
    {
        $task = $this->available($this->eligible($request), $id)->first();
        abort_unless($task, 404, '任务不存在或不可用');

        return $this->success($task);
    }

    public function start(Request $request, int $id)
    {
        $user = $this->eligible($request);
        $result = DB::transaction(function () use ($request, $user, $id) {
            $this->lockEligible($user);
            $task = DB::table('moxtu_tasks')->where('id', $id)->lockForUpdate()->first();
            abort_unless($task, 404, '任务不存在');
            abort_unless($task->type === 'ad', 409, '广告任务类型不匹配');
            $this->checkTask($task, $user);
            $now = now();
            $period = $this->periodKey($task->period, $now);
            $claim = DB::table('moxtu_task_claims')->where('task_id', $id)
                ->where('user_id', $user->id)->where('period_key', $period)->lockForUpdate()->first();
            abort_if($claim?->status === 'completed', 409, '本周期已经完成任务');

            if ($claim && $claim->status === 'pending'
                && Carbon::parse($claim->expires_at)->gt($now)
                && ($this->jsonConfig($claim->evidence)['task_version'] ?? null) === $task->updated_at) {
                $sessionNonce = $this->jsonConfig($claim->evidence)['nonce'];
                $token = hash_hmac('sha256', $sessionNonce, (string) config('app.key'));
            } else {
                $sessionNonce = bin2hex(random_bytes(32));
                $token = hash_hmac('sha256', $sessionNonce, (string) config('app.key'));
                $eligibleAt = $now->copy()->addSeconds($task->countdown_seconds);
                $attributes = [
                    'task_id' => $id,
                    'user_id' => $user->id,
                    'period_key' => $period,
                    'session_token_hash' => hash('sha512', $token),
                    'started_at' => $now->format('Y-m-d H:i:s.u'),
                    'eligible_at' => $eligibleAt->format('Y-m-d H:i:s.u'),
                    'expires_at' => $eligibleAt->copy()->addMinutes(10)->format('Y-m-d H:i:s.u'),
                    'clicked_at' => null,
                    'completed_at' => null,
                    'status' => 'pending',
                    'evidence' => json_encode(['type' => 'ad', 'task_version' => $task->updated_at, 'nonce' => $sessionNonce]),
                    'ip_hash' => $this->requestIpHash($request),
                    'user_agent_hash' => $this->userAgentHash($request),
                    'created_at' => $now,
                    'updated_at' => $now,
                ];
                if ($claim) {
                    DB::table('moxtu_task_claims')->where('id', $claim->id)->update($attributes);
                    $claimId = $claim->id;
                } else {
                    $claimId = DB::table('moxtu_task_claims')->insertGetId($attributes);
                }
                $claim = DB::table('moxtu_task_claims')->where('id', $claimId)->first();
            }

            return [
                'task' => $this->taskPayload($task),
                'claim_id' => $claim->id,
                'session_token' => $token,
                'server_time' => $now->getTimestampMs() / 1000,
                'eligible_at' => Carbon::parse($claim->eligible_at)->getTimestampMs() / 1000,
                'expires_at' => Carbon::parse($claim->expires_at)->getTimestampMs() / 1000,
            ];
        }, 3);

        return $this->success($result, 201);
    }

    public function startShare(Request $request, int $id)
    {
        $user = $this->eligible($request);
        $result = DB::transaction(function () use ($request, $user, $id) {
            $this->lockEligible($user);
            $task = DB::table('moxtu_tasks')->where('id', $id)->lockForUpdate()->first();
            abort_unless($task && $task->type === 'share', 404, '图片分享任务不存在');
            $this->checkTask($task, $user);
            $now = now();
            $eligibleAt = $now->copy()->startOfSecond()->addSecond();
            $period = $this->periodKey($task->period, $now);
            $claim = DB::table('moxtu_task_claims')->where('task_id', $id)
                ->where('user_id', $user->id)->where('period_key', $period)->lockForUpdate()->first();
            abort_if($claim?->status === 'completed', 409, '本周期已经完成任务');

            if ($claim && $claim->status === 'pending'
                && Carbon::parse($claim->expires_at)->gt($now)
                && ($this->jsonConfig($claim->evidence)['task_version'] ?? null) === $task->updated_at) {
                $sessionNonce = $this->jsonConfig($claim->evidence)['nonce'];
                $token = hash_hmac('sha256', $sessionNonce, (string) config('app.key'));
            } else {
                $sessionNonce = bin2hex(random_bytes(32));
                $token = hash_hmac('sha256', $sessionNonce, (string) config('app.key'));
                $attributes = [
                    'task_id' => $id,
                    'user_id' => $user->id,
                    'period_key' => $period,
                    'session_token_hash' => hash('sha512', $token),
                    'started_at' => $now->format('Y-m-d H:i:s.u'),
                    'eligible_at' => $eligibleAt->format('Y-m-d H:i:s.u'),
                    'expires_at' => $now->copy()->addMinutes(30)->format('Y-m-d H:i:s.u'),
                    'status' => 'pending',
                    'evidence' => json_encode(['type' => 'share', 'task_version' => $task->updated_at, 'nonce' => $sessionNonce]),
                    'ip_hash' => $this->requestIpHash($request),
                    'user_agent_hash' => $this->userAgentHash($request),
                    'created_at' => $now,
                    'updated_at' => $now,
                ];
                if ($claim) {
                    DB::table('moxtu_task_claims')->where('id', $claim->id)->update($attributes);
                    $claimId = $claim->id;
                } else {
                    $claimId = DB::table('moxtu_task_claims')->insertGetId($attributes);
                }
                $claim = DB::table('moxtu_task_claims')->where('id', $claimId)->first();
            }

            return [
                'task' => $this->taskPayload($task),
                'claim_id' => $claim->id,
                'session_token' => $token,
                'server_time' => $now->getTimestampMs() / 1000,
                'eligible_at' => Carbon::parse($claim->eligible_at)->getTimestampMs() / 1000,
                'expires_at' => Carbon::parse($claim->expires_at)->getTimestampMs() / 1000,
            ];
        }, 3);

        return $this->success($result, 201);
    }

    public function click(Request $request, int $id)
    {
        $user = $this->eligible($request);
        $request->validate(['session_token' => ['required', 'string', 'size:64']]);
        $claim = DB::table('moxtu_task_claims')->where('task_id', $id)->where('user_id', $user->id)
            ->where('session_token_hash', hash('sha512', $request->input('session_token')))
            ->where('status', 'pending')->where('expires_at', '>', now())->first();
        abort_unless($claim, 409, '任务会话无效');
        DB::table('moxtu_task_claims')->where('id', $claim->id)->update(['clicked_at' => now(), 'updated_at' => now()]);

        return $this->success(['clicked' => true]);
    }

    public function complete(Request $request, int $id)
    {
        $user = $this->eligible($request);
        $request->validate(['session_token' => ['required', 'string', 'size:64']]);
        $rewards = DB::transaction(function () use ($request, $user, $id) {
            $this->lockEligible($user);
            $task = DB::table('moxtu_tasks')->where('id', $id)->lockForUpdate()->first();
            abort_unless($task, 404, '任务不存在');
            abort_unless($task->type === 'ad', 409, '广告任务类型不匹配');
            $this->checkTask($task, $user);
            $now = now();
            $claim = DB::table('moxtu_task_claims')->where('task_id', $id)
                ->where('user_id', $user->id)
                ->where('session_token_hash', hash('sha512', $request->input('session_token')))
                ->lockForUpdate()->first();
            abort_unless($claim && $claim->status === 'pending', 409, '任务会话无效或已经处理');
            abort_unless($claim->period_key === $this->periodKey($task->period, $now), 409, '任务会话已跨周期');
            abort_unless(($this->jsonConfig($claim->evidence)['task_version'] ?? null) === $task->updated_at, 409, '任务配置已改变，请重新开始');
            abort_if(Carbon::parse($claim->eligible_at)->gt($now), 409, '倒计时尚未结束');
            abort_if(Carbon::parse($claim->expires_at)->lte($now), 410, '任务会话已过期');
            $result = app(TaskRewardController::class)->grant($task, $claim, $user, $now);
            DB::table('moxtu_task_claims')->where('id', $claim->id)->update([
                'status' => 'completed', 'completed_at' => $now, 'updated_at' => $now,
                'evidence' => json_encode(['type' => 'ad', 'server_seconds' => $task->countdown_seconds]),
            ]);

            return $result;
        }, 3);

        return $this->success(['rewards' => $rewards]);
    }

    public function completeShare(Request $request, int $id)
    {
        $user = $this->eligible($request);
        $request->validate([
            'session_token' => ['required', 'string', 'size:64'],
            'share_id' => ['required', 'integer', 'min:1'],
        ]);
        $result = DB::transaction(function () use ($request, $user, $id) {
            $this->lockEligible($user);
            $task = DB::table('moxtu_tasks')->where('id', $id)->lockForUpdate()->first();
            abort_unless($task && $task->type === 'share', 404, '图片分享任务不存在');
            $this->checkTask($task, $user);
            $now = now();
            $claim = DB::table('moxtu_task_claims')->where('task_id', $id)
                ->where('user_id', $user->id)
                ->where('session_token_hash', hash('sha512', $request->input('session_token')))
                ->lockForUpdate()->first();
            abort_unless($claim && $claim->status === 'pending', 409, '任务会话无效或已经处理');
            abort_unless($claim->period_key === $this->periodKey($task->period, $now), 409, '任务会话已跨周期');
            abort_unless(($this->jsonConfig($claim->evidence)['type'] ?? null) === 'share'
                && ($this->jsonConfig($claim->evidence)['task_version'] ?? null) === $task->updated_at, 409, '任务配置已改变，请重新开始');
            abort_if(Carbon::parse($claim->eligible_at)->gt($now), 409, '请等待倒计时结束后再上传图片');
            abort_if(Carbon::parse($claim->expires_at)->lte($now), 410, '任务会话已过期');

            $share = DB::table('shares')->where('id', (int) $request->input('share_id'))
                ->where('user_id', $user->id)->where('type', 'photo')
                ->where(fn ($query) => $query->whereNull('password')->orWhere('password', ''))
                ->where(fn ($query) => $query->whereNull('expired_at')->orWhere('expired_at', '>', $now))
                ->lockForUpdate()
                ->first();
            $startedSecond = Carbon::parse($claim->started_at)->startOfSecond();
            abort_unless($share && Carbon::parse($share->created_at)->gt($startedSecond), 409, '分享链接须在本次任务开始后新建且保持可访问');
            abort_if(DB::table('moxtu_task_claims')->where('verified_share_id', $share->id)->exists(), 409, '该分享已经用于领取奖励');
            $photoCount = DB::table('shareables')
                ->join('photos', 'photos.id', '=', 'shareables.shareable_id')
                ->where('shareables.share_id', $share->id)
                ->where('shareables.shareable_type', Photo::class)
                ->where('photos.user_id', $user->id)
                ->whereNull('photos.deleted_at')
                ->where('photos.created_at', '>', $startedSecond)
                ->distinct('photos.id')->count('photos.id');
            $required = (int) ($this->jsonConfig($task->validator_config)['required_photo_count'] ?? 0);
            abort_unless($required > 0 && $photoCount >= $required, 409, '分享中符合条件的新图片数量不足');

            $result = app(TaskRewardController::class)->grant($task, $claim, $user, $now);
            DB::table('moxtu_task_claims')->where('id', $claim->id)->update([
                'status' => 'completed',
                'completed_at' => $now,
                'verified_share_id' => $share->id,
                'updated_at' => $now,
                'evidence' => json_encode([
                    'type' => 'share',
                    'share_id' => $share->id,
                    'photo_count' => $photoCount,
                ]),
            ]);

            return ['rewards' => $result, 'share_id' => $share->id, 'photo_count' => $photoCount];
        }, 3);

        return $this->success($result);
    }

    public function checkIn(Request $request, int $id)
    {
        $user = $this->eligible($request);
        $result = DB::transaction(function () use ($request, $user, $id) {
            $this->lockEligible($user);
            $task = DB::table('moxtu_tasks')->where('id', $id)->lockForUpdate()->first();
            abort_unless($task && $task->type === 'checkin', 404, '签到任务不存在');
            $this->checkTaskWindow($task);
            $now = Carbon::now('Asia/Shanghai');
            $today = $now->toDateString();
            $existing = DB::table('moxtu_task_checkins')->where('task_id', $id)
                ->where('user_id', $user->id)->where('checkin_date', $today)->first();
            $target = (int) ($this->jsonConfig($task->validator_config)['streak_days'] ?? 0);
            abort_unless($target >= 2 && $target <= 365, 409, '连续签到配置无效');

            if ($existing) {
                return [
                    'checked_in_today' => true,
                    'already_checked_in' => true,
                    'streak_days' => (int) $existing->streak_days,
                    'streak_target' => $target,
                    'rewarded' => $existing->reward_claim_id !== null,
                    'rewards' => [],
                ];
            }
            $this->checkTask($task, $user);

            $yesterday = Carbon::parse($today, 'Asia/Shanghai')->subDay()->toDateString();
            $previous = DB::table('moxtu_task_checkins')->where('task_id', $id)
                ->where('user_id', $user->id)->where('checkin_date', '<', $today)
                ->orderByDesc('checkin_date')->first();
            $streak = $previous && $previous->checkin_date === $yesterday && $previous->streak_days < $target
                ? (int) $previous->streak_days + 1 : 1;
            $checkinId = DB::table('moxtu_task_checkins')->insertGetId([
                'task_id' => $id,
                'user_id' => $user->id,
                'checkin_date' => $today,
                'streak_days' => $streak,
                'created_at' => $now,
            ]);
            $rewards = [];
            $claimId = null;
            if ($streak === $target) {
                $periodKey = 'checkin-'.$today;
                $claimId = DB::table('moxtu_task_claims')->insertGetId([
                    'task_id' => $id,
                    'user_id' => $user->id,
                    'period_key' => $periodKey,
                    'session_token_hash' => hash('sha512', "checkin|$id|{$user->id}|$today"),
                    'started_at' => Carbon::parse($today, 'Asia/Shanghai')->startOfDay()->subDays($target - 1)->format('Y-m-d H:i:s'),
                    'eligible_at' => $now,
                    'expires_at' => $now->copy()->addMinutes(10),
                    'completed_at' => $now,
                    'status' => 'completed',
                    'evidence' => json_encode(['type' => 'checkin', 'streak_days' => $target, 'checkin_date' => $today]),
                    'created_at' => $now,
                    'updated_at' => $now,
                ]);
                $claim = DB::table('moxtu_task_claims')->where('id', $claimId)->first();
                $rewards = app(TaskRewardController::class)->grant($task, $claim, $user, $now);
                DB::table('moxtu_task_checkins')->where('id', $checkinId)->update(['reward_claim_id' => $claimId]);
            }

            return [
                'checked_in_today' => true,
                'already_checked_in' => false,
                'streak_days' => $streak,
                'streak_target' => $target,
                'rewarded' => $claimId !== null,
                'rewards' => $rewards,
            ];
        }, 3);

        return $this->success($result);
    }

    public function history(Request $request)
    {
        $user = $this->authenticatedUser($request);
        abort_unless($user, 403, '当前用户不可访问');
        $rows = DB::table('moxtu_task_claims as c')->join('moxtu_tasks as t', 't.id', '=', 'c.task_id')
            ->where('c.user_id', $user->id)->orderByDesc('c.id')->limit(200)
            ->get(['c.id', 'c.task_id', 'c.period_key', 'c.status', 'c.started_at', 'c.eligible_at', 'c.expires_at', 'c.completed_at', 't.title as task_title']);

        return $this->success($rows);
    }
}
