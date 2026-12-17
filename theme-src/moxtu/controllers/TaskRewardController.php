<?php

namespace Themes\Moxtu\Controllers;

use App\Models\User;
use Illuminate\Support\Carbon;
use Illuminate\Support\Facades\DB;

class TaskRewardController extends MoxtuController
{
    public function grant(object $task, object $claim, User $user, Carbon $now): array
    {
        $config = $this->jsonConfig($task->reward_config);
        $type = $task->reward_type;
        $duration = (int) ($config['duration_seconds'] ?? 0);
        $delay = (int) ($config['delay_seconds'] ?? 0);
        $startsAt = $now->copy()->addSeconds($delay);
        $expiresAt = $duration > 0 ? $startsAt->copy()->addSeconds($duration) : null;
        $rewards = [];
        $group = null;

        if (in_array($type, ['group', 'combined'], true)) {
            $group = $this->rewardGroups()->where('candidate.id', (int) ($config['group_id'] ?? 0))->first();
            abort_unless($group && $duration > 0 && $delay === 0, 409, '角色组奖励配置已失效');
            $otherGroup = DB::table('user_groups as ug')->join('groups as g', 'g.id', '=', 'ug.group_id')
                ->where('ug.user_id', $user->id)->whereNull('ug.deleted_at')->whereNull('g.deleted_at')
                ->where('g.is_default', false)
                ->where(fn ($query) => $query->whereNull('ug.expired_at')->orWhere('ug.expired_at', '>', $now))
                ->exists();
            abort_if($otherGroup, 409, '存在其他角色组或排队权益，不能领取上传奖励');
        }

        foreach (['capacity', 'group'] as $kind) {
            if (!($type === $kind || $type === 'combined')) {
                continue;
            }
            $attributes = [
                'user_id' => $user->id, 'order_id' => null, 'from' => 'system',
                'started_at' => $startsAt, 'expired_at' => $expiresAt, 'created_at' => $now, 'updated_at' => $now,
            ];
            $metadata = $kind === 'capacity'
                ? ['capacity_kib' => (int) ($config['capacity_kib'] ?? 0)]
                : ['group_id' => $group->id, 'group_name' => $group->name];
            abort_if($kind === 'capacity' && $metadata['capacity_kib'] <= 0, 409, '容量奖励配置已失效');
            $nativeId = DB::table($kind === 'capacity' ? 'user_capacities' : 'user_groups')->insertGetId([
                ...$attributes,
                ...($kind === 'capacity' ? ['capacity' => $metadata['capacity_kib']] : ['group_id' => $group->id]),
            ]);
            $ledgerId = DB::table('moxtu_reward_ledger')->insertGetId([
                'claim_id' => $claim->id, 'user_id' => $user->id, 'reward_type' => $kind, 'native_record_id' => $nativeId,
                'idempotency_key' => "claim-{$claim->id}-{$kind}", 'starts_at' => $startsAt, 'expires_at' => $expiresAt,
                'status' => 'granted', 'metadata' => json_encode($metadata), 'created_at' => $now, 'updated_at' => $now,
            ]);
            $rewards[] = [
                'id' => $ledgerId, 'reward_type' => $kind, 'starts_at' => $startsAt->toDateTimeString(),
                'expires_at' => $expiresAt?->toDateTimeString(), 'metadata' => $metadata,
            ];
        }

        abort_if($rewards === [], 409, '奖励配置为空');
        return $rewards;
    }
}
