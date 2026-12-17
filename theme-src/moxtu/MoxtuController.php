<?php

namespace Themes\Moxtu\Controllers;

use App\Models\Group;
use App\Models\User;
use App\UserStatus;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\Request;
use Illuminate\Support\Carbon;
use Illuminate\Support\Facades\DB;
use Illuminate\Support\Facades\Storage;

abstract class MoxtuController
{
    protected function success(mixed $data = null, int $status = 200): JsonResponse
    {
        return response()->json(['status' => 'success', 'data' => $data], $status);
    }

    protected function authenticatedUser(Request $request): ?User
    {
        $user = $request->user();
        if (!$user instanceof User) {
            return null;
        }

        return $user->status === UserStatus::Normal && $user->tokenCan('*') ? $user : null;
    }

    protected function currentGroup(User $user): ?Group
    {
        return $user->group()->with('group')->first()?->group;
    }

    protected function isEligible(User $user): bool
    {
        return $this->currentGroup($user)?->is_default === true;
    }

    protected function periodKey(string $period, Carbon $now): string
    {
        return match ($period) {
            'once' => 'once',
            'weekly' => $now->format('o-\WW'),
            'monthly' => $now->format('Y-m'),
            default => $now->format('Y-m-d'),
        };
    }

    protected function taskPayload(object|array $task): array
    {
        $task = (array) $task;
        $task['validator_config'] = $this->jsonConfig($task['validator_config']);
        $task['reward_config'] = $this->jsonConfig($task['reward_config']);
        if ($task['reward_type'] !== 'capacity') {
            $group = $this->rewardGroups()->where('candidate.id', $task['reward_config']['group_id'] ?? 0)->first();
            if ($group) {
                $limits = $this->jsonConfig($group->options);
                $minute = $limits['limit_per_minute'] ? $limits['limit_per_minute'].' 张' : '不限';
                $task['reward_config']['group_name'] = "{$group->name} · 并发 {$limits['limit_concurrent_upload']} · 每分钟 {$minute}";
            }
        }
        $task['ad_image_url'] = !empty($task['ad_image_path'])
            ? Storage::disk('public')->url($task['ad_image_path'])
            : null;
        return $task;
    }

    protected function validTaskQuery()
    {
        $now = now();

        return DB::table('moxtu_tasks')
            ->whereNull('deleted_at')
            ->where('enabled', true)
            ->where(function ($query) use ($now) {
                $query->whereNull('active_from')->orWhere('active_from', '<=', $now);
            })
            ->where(function ($query) use ($now) {
                $query->whereNull('active_until')->orWhere('active_until', '>', $now);
            });
    }

    protected function requestIpHash(Request $request): string
    {
        return hash_hmac('sha256', (string) $request->ip(), (string) config('app.key'));
    }

    protected function userAgentHash(Request $request): string
    {
        return hash_hmac('sha256', (string) $request->userAgent(), (string) config('app.key'));
    }

    protected function jsonConfig(mixed $value): array
    {
        if (is_array($value)) {
            return $value;
        }

        if (is_string($value)) {
            return json_decode($value, true) ?: [];
        }

        return [];
    }

    protected function rewardGroups(): \Illuminate\Database\Query\Builder
    {
        return DB::table('groups as candidate')
            ->crossJoin('groups as base')
            ->where('base.is_default', true)->whereNull('base.deleted_at')
            ->where('candidate.is_default', false)->where('candidate.is_guest', false)
            ->whereNull('candidate.deleted_at')->where('candidate.name', 'like', '任务奖励%')
            ->whereNotExists(fn ($query) => $query->selectRaw('1')->from('plan_groups')
                ->whereColumn('plan_groups.group_id', 'candidate.id'))
            ->whereRaw("candidate.options->>'file_expire_seconds' = '0'")
            ->whereRaw("(candidate.options - 'limit_concurrent_upload' - 'limit_per_minute')
                = (base.options - 'limit_concurrent_upload' - 'limit_per_minute')")
            ->whereRaw("(candidate.options->>'limit_concurrent_upload')::int BETWEEN 1 AND 20")
            ->whereRaw("(candidate.options->>'limit_concurrent_upload')::int >= (base.options->>'limit_concurrent_upload')::int")
            ->whereRaw("CASE WHEN (base.options->>'limit_per_minute')::int = 0
                THEN (candidate.options->>'limit_per_minute')::int = 0
                ELSE (candidate.options->>'limit_per_minute')::int = 0
                    OR (candidate.options->>'limit_per_minute')::int >= (base.options->>'limit_per_minute')::int END")
            ->whereRaw("candidate.options <> base.options")
            ->whereRaw('NOT EXISTS ((SELECT storage_id, sort FROM group_storage WHERE group_id = candidate.id)
                EXCEPT (SELECT storage_id, sort FROM group_storage WHERE group_id = base.id))')
            ->whereRaw('NOT EXISTS ((SELECT storage_id, sort FROM group_storage WHERE group_id = base.id)
                EXCEPT (SELECT storage_id, sort FROM group_storage WHERE group_id = candidate.id))')
            ->whereRaw('NOT EXISTS ((SELECT type, driver_id, sort FROM group_driver WHERE group_id = candidate.id)
                EXCEPT (SELECT type, driver_id, sort FROM group_driver WHERE group_id = base.id))')
            ->whereRaw('NOT EXISTS ((SELECT type, driver_id, sort FROM group_driver WHERE group_id = base.id)
                EXCEPT (SELECT type, driver_id, sort FROM group_driver WHERE group_id = candidate.id))')
            ->select('candidate.id', 'candidate.name', 'candidate.options');
    }
}
