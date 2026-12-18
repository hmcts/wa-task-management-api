package uk.gov.hmcts.reform.wataskmanagementapi.utils;

import uk.gov.hmcts.reform.wataskmanagementapi.entity.TaskResource;
import uk.gov.hmcts.reform.wataskmanagementapi.repository.TaskResourceRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class IntegrationTestIndexUtils {

    public void updateIndexedAttribute(TaskResourceRepository taskResourceRepository, List<String> taskIds) {
        Iterable<TaskResource> taskResources = taskResourceRepository.findAllById(taskIds);
        taskResources.forEach(taskResource -> taskResource.setIndexed(true));
        taskResourceRepository.saveAll(taskResources);
    }

    public void indexRecord(TaskResourceRepository taskResourceRepository) {
        List<String> ids = new ArrayList<>();
        taskResourceRepository.findAll().forEach(taskResource -> ids.add(taskResource.getTaskId()));
        ids.forEach(id -> {
            Optional<TaskResource> taskResource = taskResourceRepository.findById(id);
            TaskResource task = taskResource.get();
            task.setIndexed(true);
            taskResourceRepository.save(task);
        });
    }

}
